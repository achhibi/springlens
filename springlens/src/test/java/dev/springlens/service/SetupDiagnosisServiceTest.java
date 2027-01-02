package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;

import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.LogTailService.LogSnapshot;
import dev.springlens.service.ReadOnlyJdbcExecutor.ConnectionFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class SetupDiagnosisServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @TempDir
    Path tempDir;

    private SpringLensProperties properties;
    private ActuatorClient actuatorClient;
    private LogTailService logTailService;
    private ConnectionFactory connectionFactory;
    private Connection connection;
    private PreparedStatement statement;
    private static String lastSql;
    private boolean pgStatAvailable;
    private boolean dbSelectFails;
    private boolean pgStatQueryThrows;

    @BeforeEach
    void setUp() throws Exception {
        properties = new SpringLensProperties();
        properties.setTargetBaseUrl("http://localhost:8080");
        properties.setActuatorBaseUrl("http://localhost:8080/actuator");
        properties.setDbUrl("jdbc:postgresql://localhost:5432/app");
        properties.setDbUser("reader");
        properties.setDbPassword("db-secret-password");
        properties.setLogFile(tempDir.resolve("app.log").toString());

        actuatorClient = mock(ActuatorClient.class);
        logTailService = mock(LogTailService.class);
        connectionFactory = mock(ConnectionFactory.class);
        connection = mock(Connection.class);
        statement = mock(PreparedStatement.class);

        Path defaultLog = tempDir.resolve("app.log");
        Files.writeString(defaultLog, "2026-12-29 INFO started\n");
        Files.setLastModifiedTime(defaultLog, FileTime.from(NOW.minus(Duration.ofMinutes(1))));
        long defaultSize = Files.size(defaultLog);
        when(logTailService.snapshot())
                .thenReturn(new LogSnapshot(defaultLog, defaultSize, "key", defaultSize));

        when(actuatorClient.getJson(anyString())).thenReturn(jsonMapper.createObjectNode());
        when(connectionFactory.open(anyString(), anyString(), anyString())).thenReturn(connection);
        // checkDatabase probes connectivity with isValid before any SQL; an unstubbed mock would return false.
        when(connection.isValid(ArgumentMatchers.anyInt())).thenReturn(true);
        when(connection.prepareStatement(anyString())).thenAnswer(invocation -> {
            lastSql = invocation.getArgument(0);
            return statement;
        });
        when(statement.executeQuery()).thenAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("to_regclass")) {
                if (pgStatQueryThrows) {
                    throw new SQLException("permission denied for schema public", "42501");
                }
                ResultSet rs = mock(ResultSet.class);
                when(rs.next()).thenReturn(true);
                when(rs.getBoolean(1)).thenReturn(pgStatAvailable);
                return rs;
            }
            if (dbSelectFails) {
                throw new SQLException("relation does not exist", "42P01");
            }
            ResultSet rs = mock(ResultSet.class);
            when(rs.next()).thenReturn(true);
            return rs;
        });
    }

    private Path stubLogFile(String content, Duration age) throws Exception {
        Path path = tempDir.resolve("app.log");
        Files.writeString(path, content);
        Instant modified = NOW.minus(age);
        Files.setLastModifiedTime(path, FileTime.from(modified));
        long size = Files.size(path);
        when(logTailService.snapshot()).thenReturn(new LogSnapshot(path, size, "key", size));
        return path;
    }

    private SetupDiagnosisService serviceWithLocalGuard() {
        return service(new LocalhostGuard());
    }

    private SetupDiagnosisService service(LocalhostGuard guard) {
        ReadOnlyJdbcExecutor executor = new ReadOnlyJdbcExecutor(properties, guard, connectionFactory);
        return new SetupDiagnosisService(properties, guard, actuatorClient, executor, logTailService, jsonMapper,
                CLOCK);
    }

    private static JsonNode check(ObjectNode out, String name) {
        for (JsonNode check : out.get("checks")) {
            if (name.equals(check.get("name").asString())) {
                return check;
            }
        }
        throw new AssertionError("Check not found: " + name);
    }

    @Test
    void reportsAllChecksOkWhenEverythingIsAvailable() throws Exception {
        pgStatAvailable = true;
        stubLogFile("2026-12-29 INFO started\n", Duration.ofMinutes(1));

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(out.get("status").asString()).isEqualTo("OK");
        assertThat(out.get("summary").get("fail").asInt()).isZero();
        assertThat(out.get("summary").get("warn").asInt()).isZero();
        assertThat(out.get("summary").get("ok").asInt()).isEqualTo(16);
        assertThat(out.get("checks").size()).isEqualTo(16);
        assertThat(check(out, "target-url").get("status").asString()).isEqualTo("OK");
        assertThat(check(out, "actuator-url").get("status").asString()).isEqualTo("OK");
        assertThat(check(out, "host-policy").get("status").asString()).isEqualTo("OK");
        assertThat(check(out, "oauth2").get("status").asString()).isEqualTo("OK");
        assertThat(check(out, "actuator.health").get("status").asString()).isEqualTo("OK");
        for (String endpoint : new String[] { "beans", "conditions", "mappings", "env", "flyway", "loggers",
                "metrics", "threaddump" }) {
            assertThat(check(out, "actuator." + endpoint).get("status").asString()).as(endpoint).isEqualTo("OK");
        }
        assertThat(check(out, "log-file").get("status").asString()).isEqualTo("OK");
        assertThat(check(out, "db.connection").get("status").asString()).isEqualTo("OK");
        assertThat(check(out, "db.pg_stat_statements").get("status").asString()).isEqualTo("OK");
        assertThat(out.toString()).doesNotContain("db-secret-password");
        // Connectivity and statistics availability share a single connection, checked with isValid.
        verify(connectionFactory, org.mockito.Mockito.times(1)).open(anyString(), anyString(), anyString());
        verify(connection).isValid(5);

        verify(connection, atLeastOnce()).setReadOnly(true);
        verify(connection, atLeastOnce()).setAutoCommit(false);
        verify(connection, atLeastOnce()).rollback();
        verify(connection, atLeastOnce()).close();
    }

    @Test
    void warnsWhenLogFileAndDatabaseAreNotConfigured() {
        properties.setLogFile("");
        properties.setDbUrl("");

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(out.get("status").asString()).isEqualTo("WARN");
        assertThat(out.get("summary").get("fail").asInt()).isZero();
        JsonNode log = check(out, "log-file");
        assertThat(log.get("status").asString()).isEqualTo("WARN");
        assertThat(log.get("code").asString()).isEqualTo("LOG_FILE_NOT_CONFIGURED");
        JsonNode db = check(out, "db.connection");
        assertThat(db.get("status").asString()).isEqualTo("WARN");
        assertThat(db.get("code").asString()).isEqualTo("DB_NOT_CONFIGURED");
        verifyNoInteractions(logTailService, connectionFactory);
    }

    @Test
    void missingHealthEndpointIsWarnAndStillChecksOtherEndpoints() {
        when(actuatorClient.getJson("/health")).thenThrow(
                new SpringLensException("ACTUATOR_ENDPOINT_NOT_FOUND", "not exposed"));
        pgStatAvailable = true;
        try {
            stubLogFile("log\n", Duration.ofMinutes(1));
        }
        catch (Exception ex) {
            throw new RuntimeException(ex);
        }

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(out.get("status").asString()).isEqualTo("WARN");
        JsonNode health = check(out, "actuator.health");
        assertThat(health.get("status").asString()).isEqualTo("WARN");
        assertThat(health.get("code").asString()).isEqualTo("ACTUATOR_ENDPOINT_NOT_FOUND");
        assertThat(check(out, "actuator.beans").get("status").asString()).isEqualTo("OK");
    }

    @Test
    void deniedHealthEndpointFailsAndSkipsEndpointProbing() {
        when(actuatorClient.getJson("/health")).thenThrow(
                new SpringLensException("ACTUATOR_ACCESS_DENIED", "denied", "open locally"));

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(out.get("status").asString()).isEqualTo("FAIL");
        assertThat(check(out, "actuator.health").get("status").asString()).isEqualTo("FAIL");
        assertThat(check(out, "actuator.endpoints").get("status").asString()).isEqualTo("FAIL");
        verify(actuatorClient, never()).getJson("/beans");
        verify(actuatorClient, never()).getJson("/metrics");
        // Les contrôles indépendants d'Actuator (log et base) restent exécutés.
        assertThat(check(out, "log-file").get("status").asString()).isEqualTo("OK");
        assertThat(check(out, "db.connection").get("status").asString()).isEqualTo("OK");
    }

    @Test
    void unreachableActuatorFailsAndSkipsEndpointProbing() {
        when(actuatorClient.getJson("/health")).thenThrow(
                new SpringLensException("TARGET_UNREACHABLE", "connection refused", "start the app"));

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(out.get("status").asString()).isEqualTo("FAIL");
        assertThat(check(out, "actuator.health").get("code").asString()).isEqualTo("TARGET_UNREACHABLE");
        assertThat(check(out, "actuator.endpoints").get("status").asString()).isEqualTo("FAIL");
        verify(actuatorClient, never()).getJson("/beans");
    }

    @Test
    void reportsNotExposedEndpointsAsWarnWithExposeHint() throws Exception {
        when(actuatorClient.getJson("/flyway")).thenThrow(
                new SpringLensException("ACTUATOR_ENDPOINT_NOT_FOUND", "/actuator/flyway was not found (HTTP 404)."));
        pgStatAvailable = true;
        stubLogFile("log\n", Duration.ofMinutes(1));

        ObjectNode out = serviceWithLocalGuard().diagnose();

        JsonNode flyway = check(out, "actuator.flyway");
        assertThat(flyway.get("status").asString()).isEqualTo("WARN");
        assertThat(flyway.get("code").asString()).isEqualTo("ACTUATOR_ENDPOINT_NOT_FOUND");
        assertThat(flyway.get("hint").asString()).contains("management.endpoints.web.exposure.include");
        assertThat(out.get("status").asString()).isEqualTo("WARN");
    }

    @Test
    void stopsProbingRemainingEndpointsAfterAccessDenied() {
        when(actuatorClient.getJson("/mappings")).thenThrow(
                new SpringLensException("ACTUATOR_ACCESS_DENIED", "denied"));

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(check(out, "actuator.mappings").get("status").asString()).isEqualTo("FAIL");
        assertThat(check(out, "actuator.endpoints").get("status").asString()).isEqualTo("FAIL");
        verify(actuatorClient, never()).getJson("/env");
        verify(actuatorClient, never()).getJson("/threaddump");
        assertThat(out.get("status").asString()).isEqualTo("FAIL");
    }

    @Test
    void reportsMissingLogFileAsFail() {
        when(logTailService.snapshot()).thenThrow(new SpringLensException("LOG_FILE_NOT_FOUND", "Log file not found."));

        ObjectNode out = serviceWithLocalGuard().diagnose();

        JsonNode log = check(out, "log-file");
        assertThat(log.get("status").asString()).isEqualTo("FAIL");
        assertThat(log.get("code").asString()).isEqualTo("LOG_FILE_NOT_FOUND");
        assertThat(out.get("status").asString()).isEqualTo("FAIL");
    }

    @Test
    void warnsForEmptyOrStaleLogFile() throws Exception {
        stubLogFile("", Duration.ofMinutes(1));
        ObjectNode empty = serviceWithLocalGuard().diagnose();
        JsonNode emptyLog = check(empty, "log-file");
        assertThat(emptyLog.get("status").asString()).isEqualTo("WARN");
        assertThat(emptyLog.get("message").asString()).contains("empty");

        stubLogFile("old\n", Duration.ofMinutes(43));
        ObjectNode stale = serviceWithLocalGuard().diagnose();
        JsonNode staleLog = check(stale, "log-file");
        assertThat(staleLog.get("status").asString()).isEqualTo("WARN");
        assertThat(staleLog.get("message").asString()).contains("43 minutes");
    }

    @Test
    void reportsDatabaseConnectionFailureAndSkipsPgStatProbe() throws Exception {
        when(connectionFactory.open(anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    throw new SQLException("Connection refused", "08001");
                });

        ObjectNode out = serviceWithLocalGuard().diagnose();

        JsonNode db = check(out, "db.connection");
        assertThat(db.get("status").asString()).isEqualTo("FAIL");
        assertThat(db.get("code").asString()).isEqualTo("DB_UNREACHABLE");
        assertThat(db.get("message").asString()).contains("08001");
        assertThat(out.get("status").asString()).isEqualTo("FAIL");
        verify(statement, never()).executeQuery(ArgumentMatchers.contains("to_regclass"));
    }

    @Test
    void warnsWhenPgStatStatementsIsAbsentOrCheckFails() throws Exception {
        pgStatAvailable = false;
        ObjectNode missing = serviceWithLocalGuard().diagnose();
        JsonNode pgStat = check(missing, "db.pg_stat_statements");
        assertThat(pgStat.get("status").asString()).isEqualTo("WARN");
        assertThat(pgStat.get("code").asString()).isEqualTo("PG_STAT_STATEMENTS_UNAVAILABLE");
        assertThat(pgStat.get("hint").asString()).contains("CREATE EXTENSION pg_stat_statements");

        pgStatQueryThrows = true;
        ObjectNode error = serviceWithLocalGuard().diagnose();
        JsonNode failed = check(error, "db.pg_stat_statements");
        assertThat(failed.get("status").asString()).isEqualTo("WARN");
        assertThat(failed.get("code").asString()).isEqualTo("DB_ERROR");
        assertThat(failed.get("message").asString()).contains("Could not check pg_stat_statements");
    }

    @Test
    void allowsNonLocalhostOnlyWithExplicitFlagAndWarnsAboutIt() {
        properties.setTargetBaseUrl("http://example.com:8080");
        properties.setActuatorBaseUrl("http://example.com:8080/actuator");
        properties.setAllowNonLocalhost("true");
        LocalhostGuard permissive = new LocalhostGuard(true);
        ReadOnlyJdbcExecutor executor = new ReadOnlyJdbcExecutor(properties, permissive, connectionFactory);
        SetupDiagnosisService service = new SetupDiagnosisService(properties, permissive, actuatorClient, executor,
                logTailService, jsonMapper, CLOCK);

        ObjectNode out = service.diagnose();

        assertThat(check(out, "host-policy").get("status").asString()).isEqualTo("WARN");
        assertThat(check(out, "target-url").get("status").asString()).isEqualTo("OK");
        assertThat(out.get("status").asString()).isEqualTo("WARN");
    }

    @Test
    void reportsOAuth2ConfigurationWithoutLeakingClientSecret() {
        properties.getOauth2().setEnabled(true);
        properties.getOauth2().setAuthorizationUri("http://localhost:8081/auth");
        properties.getOauth2().setTokenUri("http://localhost:8081/token");
        properties.getOauth2().setClientId("springlens");
        properties.getOauth2().setClientSecret("oauth2-client-secret-value");
        properties.getOauth2().setApplyToActuator(true);

        ObjectNode out = serviceWithLocalGuard().diagnose();

        JsonNode oauth2 = check(out, "oauth2");
        assertThat(oauth2.get("status").asString()).isEqualTo("OK");
        assertThat(oauth2.get("message").asString()).contains("http://localhost:8081/auth", "applyToActuator=true");
        assertThat(out.toString()).doesNotContain("oauth2-client-secret-value");
    }

    @Test
    void reportsInvalidOAuth2ConfigurationAsFail() {
        properties.getOauth2().setEnabled(true);
        properties.getOauth2().setAuthorizationUri("http://localhost:8081/auth");
        properties.getOauth2().setTokenUri("http://localhost:8081/token");
        properties.getOauth2().setClientId("springlens");
        properties.getOauth2().setRedirectUri("http://localhost:8765/callback");

        ObjectNode out = serviceWithLocalGuard().diagnose();

        JsonNode oauth2 = check(out, "oauth2");
        assertThat(oauth2.get("status").asString()).isEqualTo("FAIL");
        assertThat(oauth2.get("code").asString()).isEqualTo("OAUTH2_CONFIGURATION_ERROR");
        assertThat(oauth2.get("message").asString()).contains("127.0.0.1");
    }

    @Test
    void blocksNonLocalhostByDefault() {
        properties.setTargetBaseUrl("http://example.com:8080");

        ObjectNode out = serviceWithLocalGuard().diagnose();

        JsonNode targetUrl = check(out, "target-url");
        assertThat(targetUrl.get("status").asString()).isEqualTo("FAIL");
        assertThat(targetUrl.get("code").asString()).isEqualTo("NON_LOCALHOST_BLOCKED");
        assertThat(check(out, "host-policy").get("status").asString()).isEqualTo("OK");
        assertThat(out.get("status").asString()).isEqualTo("FAIL");
    }

    @Test
    void masksSecretsAppearingInFailureMessagesAndHints() {
        when(actuatorClient.getJson("/health")).thenThrow(new SpringLensException("ACTUATOR_HTTP_ERROR",
                "Actuator call failed with password=supersecret and Bearer abc.def.ghi", "use token=hidden"));

        ObjectNode out = serviceWithLocalGuard().diagnose();

        String serialized = out.toString();
        assertThat(serialized).doesNotContain("supersecret").doesNotContain("abc.def.ghi")
                .doesNotContain("hidden");
        assertThat(check(out, "actuator.health").get("message").asString()).contains("***MASKED***");
    }

    @Test
    void reportsInvalidUrlSyntaxAsFail() {
        properties.setTargetBaseUrl("http://user:pass@localhost:8080");

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(check(out, "target-url").get("status").asString()).isEqualTo("FAIL");
        assertThat(check(out, "target-url").get("message").asString()).doesNotContain("localhost:8080");
        assertThat(out.toString()).doesNotContain("user:pass@localhost");
    }

    @Test
    void masksSecretsInLogFilePathMessages() throws Exception {
        Path weird = tempDir.resolve("app-token=abc123.log");
        Files.writeString(weird, "log\n");
        Files.setLastModifiedTime(weird, FileTime.from(NOW.minus(Duration.ofMinutes(1))));
        when(logTailService.snapshot()).thenThrow(new SpringLensException("LOG_FILE_NOT_FOUND",
                "Log file not found: " + weird));
        properties.setLogFile(weird.toString());

        ObjectNode out = serviceWithLocalGuard().diagnose();

        assertThat(check(out, "log-file").get("message").asString()).contains("***MASKED***")
                .doesNotContain("abc123");
    }
}
