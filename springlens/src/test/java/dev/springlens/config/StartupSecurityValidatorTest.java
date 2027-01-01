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

    private static void assertCode(String expectedCode, StartupSecurityValidator validator) {
        SpringLensException ex = catchThrowableOfType(validator::afterPropertiesSet, SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(expectedCode);
    }
}
