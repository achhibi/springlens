package dev.springlens.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.ResultSet;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.json.JsonNodes;
import dev.springlens.oauth2.OAuth2Support;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.dialect.DatabaseDialect;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implémente l'outil {@code diagnose_setup} : vérifie la configuration de SpringLens et la
 * disponibilité des ressources nécessaires aux autres outils sans jamais renvoyer de secret.
 *
 * <p>Les contrôles couvrent les URL configurées, la politique d'hôte local, la configuration
 * OAuth2 optionnelle (sans jamais exposer le secret client), la joignabilité
 * d'Actuator et l'exposition des endpoints ({@code health}, {@code beans}, {@code conditions},
 * {@code mappings}, {@code env}, {@code flyway}, {@code loggers}, {@code metrics},
 * {@code threaddump}), le fichier de log (configuré, lisible, non vide, modifié récemment) et la
 * base PostgreSQL (connexion {@code SELECT 1}, présence de {@code pg_stat_statements}). Chaque
 * contrôle produit un statut {@code OK}, {@code WARN} ou {@code FAIL} avec un message et une
 * piste d'action ; l'outil renvoie toujours un diagnostic structuré, même si une ressource est
 * indisponible.</p>
 */
@Service
public class SetupDiagnosisService {

    /** Statut d'un contrôle réussi. */
    public static final String STATUS_OK = "OK";

    /** Statut d'un contrôle non bloquant (fonctionnalité optionnelle indisponible). */
    public static final String STATUS_WARN = "WARN";

    /** Statut d'un contrôle en échec. */
    public static final String STATUS_FAIL = "FAIL";

    /** Ancienneté au-delà de laquelle un fichier de log est signalé comme peu récent. */
    public static final Duration STALE_LOG_AGE = Duration.ofMinutes(15);

    private static final int DB_VALID_TIMEOUT_SECONDS = 5;

    private static final String[] ACTUATOR_ENDPOINTS = {
            "beans", "conditions", "mappings", "env", "flyway", "loggers", "metrics", "threaddump" };

    private static final String EXPOSE_HINT =
            "Expose the endpoint in the target application, e.g. management.endpoints.web.exposure.include="
                    + "health,info,beans,conditions,mappings,env,loggers,flyway,metrics,threaddump.";

    private final SpringLensProperties properties;
    private final LocalhostGuard guard;
    private final ActuatorClient actuatorClient;
    private final ReadOnlyJdbcExecutor jdbcExecutor;
    private final LogTailService logTailService;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final DatabaseDialect dialect;

    /**
     * Crée le service de diagnostic de configuration (horloge système par défaut).
     *
     * @param properties configuration SpringLens
     * @param guard garde de périmètre local
     * @param actuatorClient client Actuator
     * @param jdbcExecutor exécuteur JDBC lecture seule
     * @param logTailService service de lecture du fichier de log
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse
     */
    @Autowired
    public SetupDiagnosisService(SpringLensProperties properties, LocalhostGuard guard, ActuatorClient actuatorClient,
            ReadOnlyJdbcExecutor jdbcExecutor, LogTailService logTailService, JsonMapper jsonMapper) {
        this(properties, guard, actuatorClient, jdbcExecutor, logTailService, jsonMapper, Clock.systemUTC());
    }

    /**
     * Crée le service de diagnostic avec une horloge explicite (tests).
     *
     * @param properties configuration SpringLens
     * @param guard garde de périmètre local
     * @param actuatorClient client Actuator
     * @param jdbcExecutor exécuteur JDBC lecture seule
     * @param logTailService service de lecture du fichier de log
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse
     * @param clock horloge utilisée pour juger de la fraîcheur du fichier de log
     */
    public SetupDiagnosisService(SpringLensProperties properties, LocalhostGuard guard, ActuatorClient actuatorClient,
            ReadOnlyJdbcExecutor jdbcExecutor, LogTailService logTailService, JsonMapper jsonMapper, Clock clock) {
        this.properties = properties;
        this.guard = guard;
        this.actuatorClient = actuatorClient;
        this.jdbcExecutor = jdbcExecutor;
        this.logTailService = logTailService;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.dialect = java.util.Objects.requireNonNullElseGet(jdbcExecutor.dialect(),
                dev.springlens.service.dialect.PostgresDialect::new);
    }

    private record CheckResult(String name, String status, String message, String hint, String code) {
    }

    /**
     * Exécute tous les contrôles de configuration et de disponibilité.
     *
     * @return un diagnostic JSON avec un statut global ({@code OK}, {@code WARN} ou {@code FAIL}),
     *         le décompte des contrôles et la liste détaillée
     */
    public ObjectNode diagnose() {
        java.util.List<CheckResult> checks = new java.util.ArrayList<>();
        checkUrls(checks);
        checks.add(checkHostPolicy());
        checks.add(checkOAuth2());
        boolean canProbe = checkActuatorHealth(checks);
        if (canProbe) {
            checkActuatorEndpoints(checks);
        }
        else {
            checks.add(new CheckResult("actuator.endpoints", STATUS_FAIL,
                    "Actuator endpoint exposure could not be checked because the Actuator health probe failed or access was denied.",
                    "Fix the Actuator connectivity/access check first, then run diagnose_setup again.", null));
        }
        checks.add(checkLogFile());
        checkDatabase(checks);

        int ok = 0;
        int warn = 0;
        int fail = 0;
        ArrayNode checksNode = jsonMapper.createArrayNode();
        for (CheckResult check : checks) {
            switch (check.status()) {
                case STATUS_OK -> ok++;
                case STATUS_WARN -> warn++;
                default -> fail++;
            }
            ObjectNode node = checksNode.addObject();
            node.put("name", check.name());
            node.put("status", check.status());
            node.put("message", SecretMasker.maskText(check.message()));
            JsonNodes.putIfNotNull(node, "code", check.code());
            JsonNodes.putIfNotNull(node, "hint", check.hint() == null ? null : SecretMasker.maskText(check.hint()));
        }

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("status", fail > 0 ? STATUS_FAIL : (warn > 0 ? STATUS_WARN : STATUS_OK));
        ObjectNode summary = out.putObject("summary");
        summary.put("ok", ok);
        summary.put("warn", warn);
        summary.put("fail", fail);
        out.set("checks", checksNode);
        return out;
    }

    private void checkUrls(java.util.List<CheckResult> checks) {
        try {
            guard.validateHttpUri(properties.getTargetBaseUrl(), "SPRINGLENS_TARGET_BASE_URL");
            checks.add(new CheckResult("target-url", STATUS_OK,
                    "SPRINGLENS_TARGET_BASE_URL is valid: " + properties.normalizedTargetBaseUrl() + ".", null, null));
        }
        catch (SpringLensException ex) {
            checks.add(new CheckResult("target-url", STATUS_FAIL, ex.getMessage(), ex.getHint(), ex.getCode()));
        }
        try {
            guard.validateHttpUri(properties.getActuatorBaseUrl(), "SPRINGLENS_ACTUATOR_BASE_URL");
            checks.add(new CheckResult("actuator-url", STATUS_OK,
                    "SPRINGLENS_ACTUATOR_BASE_URL is valid: " + properties.normalizedActuatorBaseUrl() + ".", null, null));
        }
        catch (SpringLensException ex) {
            checks.add(new CheckResult("actuator-url", STATUS_FAIL, ex.getMessage(), ex.getHint(), ex.getCode()));
        }
    }

    private CheckResult checkHostPolicy() {
        if (guard.allowsNonLocalhost()) {
            return new CheckResult("host-policy", STATUS_WARN,
                    "SPRINGLENS_ALLOW_NON_LOCALHOST is enabled: non-localhost targets are allowed.",
                    "Keep SPRINGLENS_ALLOW_NON_LOCALHOST=false unless you explicitly need to inspect a non-local target.", null);
        }
        return new CheckResult("host-policy", STATUS_OK,
                "Localhost-only guard is active (localhost and 127.0.0.1 only).", null, null);
    }

    private CheckResult checkOAuth2() {
        if (!properties.getOauth2().isEnabled()) {
            return new CheckResult("oauth2", STATUS_OK,
                    "OAuth2 browser authentication is disabled; target calls are sent without automatic credentials.",
                    null, null);
        }
        try {
            OAuth2Support.validateConfiguration(properties.getOauth2(), guard);
        }
        catch (SpringLensException ex) {
            return new CheckResult("oauth2", STATUS_FAIL, ex.getMessage(), ex.getHint(), ex.getCode());
        }
        return new CheckResult("oauth2", STATUS_OK,
                "OAuth2 browser authentication is enabled (authorization endpoint "
                        + properties.getOauth2().getAuthorizationUri() + ", token endpoint "
                        + properties.getOauth2().getTokenUri() + ", redirect URI "
                        + properties.getOauth2().getRedirectUri() + ", applyToActuator="
                        + properties.getOauth2().isApplyToActuator() + ").",
                null, null);
    }

    private boolean checkActuatorHealth(java.util.List<CheckResult> checks) {
        try {
            actuatorClient.getJson("/health");
            checks.add(new CheckResult("actuator.health", STATUS_OK,
                    "Actuator is reachable and the health endpoint returned JSON.", null, null));
            return true;
        }
        catch (SpringLensException ex) {
            if (ErrorCodes.ACTUATOR_ENDPOINT_NOT_FOUND.equals(ex.getCode())) {
                checks.add(new CheckResult("actuator.health", STATUS_WARN,
                        "Actuator is reachable but the health endpoint is not exposed (HTTP 404).",
                        "Expose health if you want Actuator health information: " + EXPOSE_HINT, ex.getCode()));
                return true;
            }
            checks.add(new CheckResult("actuator.health", STATUS_FAIL, ex.getMessage(), ex.getHint(), ex.getCode()));
            // Injoignable ou accès refusé : inutile de sonder les autres endpoints (timeouts/403 en série).
            return !(ErrorCodes.TARGET_UNREACHABLE.equals(ex.getCode())
                    || ErrorCodes.ACTUATOR_ACCESS_DENIED.equals(ex.getCode()));
        }
    }

    private void checkActuatorEndpoints(java.util.List<CheckResult> checks) {
        for (String endpoint : ACTUATOR_ENDPOINTS) {
            try {
                actuatorClient.getJson("/" + endpoint);
                checks.add(new CheckResult("actuator." + endpoint, STATUS_OK,
                        "Endpoint /actuator/" + endpoint + " is exposed and returned JSON.", null, null));
            }
            catch (SpringLensException ex) {
                if (ErrorCodes.ACTUATOR_ENDPOINT_NOT_FOUND.equals(ex.getCode())) {
                    checks.add(new CheckResult("actuator." + endpoint, STATUS_WARN,
                            "Endpoint /actuator/" + endpoint + " is not exposed (HTTP 404).", EXPOSE_HINT, ex.getCode()));
                }
                else if (ErrorCodes.ACTUATOR_ACCESS_DENIED.equals(ex.getCode())
                        || ErrorCodes.TARGET_UNREACHABLE.equals(ex.getCode())) {
                    checks.add(new CheckResult("actuator." + endpoint, STATUS_FAIL, ex.getMessage(), ex.getHint(),
                            ex.getCode()));
                    checks.add(new CheckResult("actuator.endpoints", STATUS_FAIL,
                            "Remaining Actuator endpoints were not probed because /actuator/" + endpoint
                                    + " failed with " + ex.getCode() + ".",
                            "Fix the Actuator connectivity/access check first, then run diagnose_setup again.", null));
                    return;
                }
                else {
                    checks.add(new CheckResult("actuator." + endpoint, STATUS_FAIL, ex.getMessage(), ex.getHint(),
                            ex.getCode()));
                }
            }
        }
    }

    private CheckResult checkLogFile() {
        if (!properties.hasLogFile()) {
            return new CheckResult("log-file", STATUS_WARN,
                    "SPRINGLENS_LOG_FILE is not configured; log and SQL tracing tools are unavailable.",
                    "Set SPRINGLENS_LOG_FILE to the target application's log file and enable logging.file.name in the target.",
                    ErrorCodes.LOG_FILE_NOT_CONFIGURED);
        }
        LogTailService.LogSnapshot snapshot;
        try {
            snapshot = logTailService.snapshot();
        }
        catch (SpringLensException ex) {
            return new CheckResult("log-file", STATUS_FAIL, ex.getMessage(), ex.getHint(), ex.getCode());
        }
        if (snapshot == null) {
            return new CheckResult("log-file", STATUS_FAIL, "Log file snapshot is unavailable.",
                    "Check SPRINGLENS_LOG_FILE and try again.", ErrorCodes.LOG_READ_FAILED);
        }
        Path path = snapshot.path();
        if (!Files.isReadable(path)) {
            return new CheckResult("log-file", STATUS_FAIL,
                    "Log file is not readable: " + path + ".",
                    "Make sure SpringLens runs as a user allowed to read SPRINGLENS_LOG_FILE.", ErrorCodes.LOG_FILE_UNREADABLE);
        }
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        }
        catch (IOException ex) {
            return new CheckResult("log-file", STATUS_FAIL,
                    "Cannot read log file metadata (" + ex.getClass().getSimpleName() + ").",
                    "Check SPRINGLENS_LOG_FILE and file permissions.", ErrorCodes.LOG_FILE_UNREADABLE);
        }
        long size = attributes.size();
        Instant modified = attributes.lastModifiedTime().toInstant();
        long ageMinutes = Math.max(0, Duration.between(modified, clock.instant()).toMinutes());
        if (size == 0) {
            return new CheckResult("log-file", STATUS_WARN,
                    "Log file is readable but empty (0 bytes, last modified " + modified + ").",
                    "Generate some traffic on the target and make sure logging.file.name points to this file.", null);
        }
        if (Duration.between(modified, clock.instant()).compareTo(STALE_LOG_AGE) > 0) {
            return new CheckResult("log-file", STATUS_WARN,
                    "Log file is readable (size=" + size + " bytes) but has not been modified for " + ageMinutes
                            + " minutes (last modified " + modified + ").",
                    "Make sure SPRINGLENS_LOG_FILE is the target's active log file and that logging is not buffered indefinitely.",
                    null);
        }
        return new CheckResult("log-file", STATUS_OK,
                "Log file is readable (size=" + size + " bytes, last modified " + modified + ").", null, null);
    }

    private record DbProbe(boolean valid, Boolean statsAvailable, String statsError) {
    }

    private void checkDatabase(java.util.List<CheckResult> checks) {
        String dbName = dialect.getName();
        if (!properties.hasDb()) {
            checks.add(new CheckResult("db.connection", STATUS_WARN,
                    "SPRINGLENS_DB_URL is not configured; " + dbName + " tools are unavailable.",
                    "Set SPRINGLENS_DB_URL, SPRINGLENS_DB_USER and SPRINGLENS_DB_PASSWORD.", ErrorCodes.DB_NOT_CONFIGURED));
            return;
        }
        // A single connection serves both checks: connectivity (isValid, no SQL) then stats availability.
        DbProbe probe;
        try {
            probe = jdbcExecutor.execute(connection -> {
                if (!connection.isValid(DB_VALID_TIMEOUT_SECONDS)) {
                    return new DbProbe(false, null, null);
                }
                try (PreparedStatement statement = connection.prepareStatement(dialect.getTopQueriesAvailabilitySql())) {
                    statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
                    statement.setMaxRows(1);
                    try (ResultSet rs = statement.executeQuery()) {
                        return new DbProbe(true, rs.next() && rs.getBoolean(1), null);
                    }
                }
                catch (SQLException ex) {
                    String detail = ex.getSQLState() == null ? ex.getClass().getSimpleName()
                            : "SQLState " + ex.getSQLState();
                    return new DbProbe(true, null, detail);
                }
            });
        }
        catch (SpringLensException ex) {
            checks.add(new CheckResult("db.connection", STATUS_FAIL, ex.getMessage(), ex.getHint(), ex.getCode()));
            return;
        }
        if (!probe.valid()) {
            checks.add(new CheckResult("db.connection", STATUS_FAIL,
                    "The " + dbName + " connection was opened but is not valid (isValid returned false).",
                    "Check the database server health and SPRINGLENS_DB_URL.", ErrorCodes.DB_UNREACHABLE));
            return;
        }
        checks.add(new CheckResult("db.connection", STATUS_OK,
                "The " + dbName + " connection succeeded and is valid (read-only, Connection.isValid).", null, null));
        if (probe.statsError() != null) {
            checks.add(new CheckResult("db.pg_stat_statements", STATUS_WARN,
                    "Could not check pg_stat_statements: " + probe.statsError(),
                    "inspect_top_queries will fail until the statistics source is available.",
                    ErrorCodes.DB_ERROR));
        }
        else if (Boolean.TRUE.equals(probe.statsAvailable())) {
            checks.add(new CheckResult("db.pg_stat_statements", STATUS_OK,
                    "pg_stat_statements is visible in the current search_path.", null, null));
        }
        else {
            checks.add(new CheckResult("db.pg_stat_statements", STATUS_WARN,
                    "pg_stat_statements is not available in the current search_path.",
                    "Install the extension in the database (CREATE EXTENSION pg_stat_statements), preload it with "
                            + "shared_preload_libraries, or run the statement against the schema containing it.",
                    ErrorCodes.PG_STAT_STATEMENTS_UNAVAILABLE));
        }
    }
}
