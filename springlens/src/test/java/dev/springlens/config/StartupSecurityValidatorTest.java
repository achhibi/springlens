package dev.springlens.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.springlens.SpringLensException;
import dev.springlens.service.dialect.MariaDbDialect;
import dev.springlens.service.dialect.MySqlDialect;
import dev.springlens.service.dialect.OracleDialect;
import dev.springlens.service.dialect.PostgresDialect;
import org.junit.jupiter.api.Test;

class StartupSecurityValidatorTest {

    private static SpringLensProperties defaults() {
        SpringLensProperties properties = new SpringLensProperties();
        properties.setTargetBaseUrl("http://localhost:8080");
        properties.setActuatorBaseUrl("http://localhost:8080/actuator");
        properties.setDbUrl("");
        properties.setDbUser("reader");
        properties.setDbPassword("secret");
        properties.setAllowNonLocalhost("false");
        return properties;
    }

    @Test
    void acceptsDefaultLocalConfigurationWithoutDatabase() {
        StartupSecurityValidator validator = new StartupSecurityValidator(defaults());

        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
        assertThat(validator.databaseDialect()).isInstanceOf(PostgresDialect.class);
    }

    @Test
    void acceptsLocalConfigurationWithDatabase() {
        SpringLensProperties properties = defaults();
        properties.setDbUrl("jdbc:postgresql://127.0.0.1:5432/app");

        assertThatCode(new StartupSecurityValidator(properties)::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void exposesTheSameGuardAndDialectItValidatedWith() {
        StartupSecurityValidator validator = new StartupSecurityValidator(defaults());

        assertThat(validator.localhostGuard()).isSameAs(validator.localhostGuard());
        assertThat(validator.localhostGuard().dialect()).isSameAs(validator.databaseDialect());
        assertThat(validator.localhostGuard().allowsNonLocalhost()).isFalse();
        assertThat(validator.databaseDialectResolver().resolve(null)).isInstanceOf(PostgresDialect.class);
    }

    @Test
    void failsFastOnNonLocalTarget() {
        SpringLensProperties properties = defaults();
        properties.setTargetBaseUrl("http://example.com:8080");

        assertCode("NON_LOCALHOST_BLOCKED", new StartupSecurityValidator(properties));
    }

    @Test
    void failsFastOnNonLocalActuator() {
        SpringLensProperties properties = defaults();
        properties.setActuatorBaseUrl("http://10.0.0.5:8080/actuator");

        assertCode("NON_LOCALHOST_BLOCKED", new StartupSecurityValidator(properties));
    }

    @Test
    void failsFastOnNonLocalDatabase() {
        SpringLensProperties properties = defaults();
        properties.setDbUrl("jdbc:postgresql://db.internal:5432/app");

        assertCode("NON_LOCALHOST_DB_BLOCKED", new StartupSecurityValidator(properties));
    }

    @Test
    void failsFastOnForbiddenJdbcParameter() {
        SpringLensProperties properties = defaults();
        properties.setDbUrl("jdbc:postgresql://localhost:5432/app?host=evil.com");

        assertCode("FORBIDDEN_JDBC_PARAM", new StartupSecurityValidator(properties));
    }

    @Test
    void failsFastOnUnsupportedDatabase() {
        SpringLensProperties properties = defaults();
        properties.setDbUrl("jdbc:h2:mem:test");

        assertCode("UNSUPPORTED_DB", new StartupSecurityValidator(properties));
    }

    @Test
    void explicitFlagAllowsNonLocalTargets() {
        SpringLensProperties properties = defaults();
        properties.setTargetBaseUrl("http://example.com:8080");
        properties.setDbUrl("jdbc:postgresql://db.internal:5432/app");
        properties.setAllowNonLocalhost("TRUE");

        StartupSecurityValidator validator = new StartupSecurityValidator(properties);

        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
        assertThat(validator.localhostGuard().allowsNonLocalhost()).isTrue();
    }

    @Test
    void resolvesDialectFromJdbcUrlScheme() {
        SpringLensProperties properties = defaults();

        properties.setDbUrl("jdbc:mysql://localhost:3306/app");
        assertThat(new StartupSecurityValidator(properties).databaseDialect()).isInstanceOf(MySqlDialect.class)
                .isNotInstanceOf(MariaDbDialect.class);

        properties.setDbUrl("jdbc:mariadb://localhost:3306/app");
        assertThat(new StartupSecurityValidator(properties).databaseDialect()).isInstanceOf(MariaDbDialect.class);

        properties.setDbUrl("jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
        StartupSecurityValidator oracle = new StartupSecurityValidator(properties);
        assertThat(oracle.databaseDialect()).isInstanceOf(OracleDialect.class);
        assertThatCode(oracle::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void explicitDatabaseMustMatchTheUrlScheme() {
        SpringLensProperties properties = defaults();
        properties.setDbUrl("jdbc:mysql://localhost:3306/app");
        properties.setDatabase("oracle");

        SpringLensException ex = catchThrowableOfType(() -> new StartupSecurityValidator(properties),
                SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("INVALID_JDBC_URL");

        properties.setDatabase("sqlserver");
        ex = catchThrowableOfType(() -> new StartupSecurityValidator(properties), SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("UNSUPPORTED_DB");

        properties.setDatabase("MySQL");
        assertThat(new StartupSecurityValidator(properties).databaseDialect()).isInstanceOf(MySqlDialect.class);
    }

    @Test
    void validatesOAuth2ConfigurationWhenEnabled() {
        SpringLensProperties properties = defaults();
        configureValidOAuth2(properties);

        StartupSecurityValidator validator = new StartupSecurityValidator(properties);
        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void rejectsIncompleteOAuth2Configuration() {
        SpringLensProperties missingClient = defaults();
        configureValidOAuth2(missingClient);
        missingClient.getOauth2().setClientId(" ");
        assertCode("OAUTH2_CONFIGURATION_ERROR", new StartupSecurityValidator(missingClient));

        SpringLensProperties missingEndpoint = defaults();
        configureValidOAuth2(missingEndpoint);
        missingEndpoint.getOauth2().setTokenUri("");
        assertCode("OAUTH2_CONFIGURATION_ERROR", new StartupSecurityValidator(missingEndpoint));

        SpringLensProperties badTimeout = defaults();
        configureValidOAuth2(badTimeout);
        badTimeout.getOauth2().setAuthorizationTimeout(java.time.Duration.ZERO);
        assertCode("OAUTH2_CONFIGURATION_ERROR", new StartupSecurityValidator(badTimeout));
    }

    @Test
    void rejectsInvalidOAuth2RedirectUri() {
        for (String redirect : new String[] {
                "http://localhost:8765/callback",
                "https://127.0.0.1:8765/callback",
                "http://127.0.0.1/callback",
                "http://127.0.0.1:8765/callback?x=1",
                "http://127.0.0.1:8765/callback#frag",
                "http://user@127.0.0.1:8765/callback",
                "not a url" }) {
            SpringLensProperties properties = defaults();
            configureValidOAuth2(properties);
            properties.getOauth2().setRedirectUri(redirect);
            assertThat(catchThrowableOfType(() -> new StartupSecurityValidator(properties).afterPropertiesSet(),
                    SpringLensException.class))
                    .as("redirect URI %s", redirect)
                    .isNotNull()
                    .extracting(SpringLensException::getCode)
                    .isEqualTo("OAUTH2_CONFIGURATION_ERROR");
        }
    }

    @Test
    void appliesLocalScopeToOAuth2Endpoints() {
        SpringLensProperties properties = defaults();
        configureValidOAuth2(properties);
        properties.getOauth2().setAuthorizationUri("http://auth.example.com/auth");
        assertCode("NON_LOCALHOST_BLOCKED", new StartupSecurityValidator(properties));

        SpringLensProperties allowed = defaults();
        configureValidOAuth2(allowed);
        allowed.setAllowNonLocalhost("true");
        allowed.getOauth2().setAuthorizationUri("https://auth.example.com/auth");
        allowed.getOauth2().setTokenUri("https://auth.example.com/token");
        assertThatCode(new StartupSecurityValidator(allowed)::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void rejectsPlaintextHttpForRemoteOAuth2Endpoints() {
        SpringLensProperties remoteAuthorization = defaults();
        configureValidOAuth2(remoteAuthorization);
        remoteAuthorization.setAllowNonLocalhost("true");
        remoteAuthorization.getOauth2().setAuthorizationUri("http://auth.example.com/auth");
        remoteAuthorization.getOauth2().setTokenUri("https://auth.example.com/token");
        assertCode("OAUTH2_CONFIGURATION_ERROR", new StartupSecurityValidator(remoteAuthorization));

        SpringLensProperties remoteToken = defaults();
        configureValidOAuth2(remoteToken);
        remoteToken.setAllowNonLocalhost("true");
        remoteToken.getOauth2().setAuthorizationUri("https://auth.example.com/auth");
        remoteToken.getOauth2().setTokenUri("http://auth.example.com/token");
        assertCode("OAUTH2_CONFIGURATION_ERROR", new StartupSecurityValidator(remoteToken));

        SpringLensProperties localHttp = defaults();
        configureValidOAuth2(localHttp);
        localHttp.setAllowNonLocalhost("true");
        localHttp.getOauth2().setAuthorizationUri("http://localhost:8081/auth");
        localHttp.getOauth2().setTokenUri("http://127.0.0.1:8081/token");
        assertThatCode(new StartupSecurityValidator(localHttp)::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void ignoresOAuth2SettingsWhenDisabled() {
        SpringLensProperties properties = defaults();
        properties.getOauth2().setAuthorizationUri("not a url");
        properties.getOauth2().setRedirectUri("invalid");

        assertThatCode(new StartupSecurityValidator(properties)::afterPropertiesSet).doesNotThrowAnyException();
    }

    private static void configureValidOAuth2(SpringLensProperties properties) {
        SpringLensProperties.OAuth2 oauth2 = properties.getOauth2();
        oauth2.setEnabled(true);
        oauth2.setAuthorizationUri("http://localhost:8081/realms/demo/protocol/openid-connect/auth");
        oauth2.setTokenUri("http://localhost:8081/realms/demo/protocol/openid-connect/token");
        oauth2.setClientId("springlens");
        oauth2.setRedirectUri("http://127.0.0.1:8765/callback");
    }

    private static void assertCode(String expectedCode, StartupSecurityValidator validator) {
        SpringLensException ex = catchThrowableOfType(validator::afterPropertiesSet, SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(expectedCode);
    }
}
