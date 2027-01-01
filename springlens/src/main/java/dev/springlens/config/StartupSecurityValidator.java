package dev.springlens.config;

import dev.springlens.SpringLensException;
import dev.springlens.oauth2.OAuth2Support;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.DatabaseDialectResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Builds the local-scope security beans and validates the configured URLs before anything can use them.
 *
 * <p>The database dialect and the {@link LocalhostGuard} are computed once in the constructor from
 * {@link SpringLensProperties} alone, then exposed as beans. The class therefore depends on nothing it
 * produces, which removes the former circular reference (a configuration class injecting the very
 * {@code LocalhostGuard} it declared).</p>
 *
 * <p>{@link #afterPropertiesSet()} runs while this configuration bean is being initialised, i.e. before
 * Spring can call any of its {@code @Bean} factory methods. Since every HTTP client and the JDBC executor
 * depend on the {@code LocalhostGuard} bean, an invalid or non-local URL aborts startup before any network
 * or JDBC call is possible (fail fast). The same guard is applied again on every call.</p>
 */
@Configuration(proxyBeanMethods = false)
public class StartupSecurityValidator implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(StartupSecurityValidator.class);

    private final SpringLensProperties properties;
    private final DatabaseDialectResolver resolver;
    private final DatabaseDialect dialect;
    private final LocalhostGuard guard;

    /**
     * Resolves the database dialect and creates the local-scope guard.
     *
     * @param properties SpringLens configuration
     * @throws SpringLensException code {@code UNSUPPORTED_DB} if {@code SPRINGLENS_DATABASE} is unknown, code
     *         {@code INVALID_JDBC_URL} if it contradicts the scheme of {@code SPRINGLENS_DB_URL}
     */
    public StartupSecurityValidator(SpringLensProperties properties) {
        this.properties = properties;
        this.resolver = new DatabaseDialectResolver();
        this.dialect = resolver.resolve(properties.getDatabase(), properties.getDbUrl());
        this.guard = new LocalhostGuard(properties.isAllowNonLocalhost(), dialect);
    }

    /**
     * The single dialect resolver of the application.
     *
     * @return the resolver used to compute {@link #databaseDialect()}
     */
    @Bean
    public DatabaseDialectResolver databaseDialectResolver() {
        return resolver;
    }

    /**
     * The database dialect resolved from {@code SPRINGLENS_DATABASE} and {@code SPRINGLENS_DB_URL}
     * (PostgreSQL when nothing is configured).
     *
     * @return the active dialect
     */
    @Bean
    public DatabaseDialect databaseDialect() {
        return dialect;
    }

    /**
     * The local-scope guard shared by the HTTP clients, the JDBC executor and the setup diagnosis.
     *
     * @return the guard, configured with the active dialect and {@code SPRINGLENS_ALLOW_NON_LOCALHOST}
     */
    @Bean
    public LocalhostGuard localhostGuard() {
        return guard;
    }

    /**
     * Validates the configured URLs at startup.
     *
     * @throws SpringLensException if a configured URL is invalid or points to a non-local host without
     *         explicit authorization
     */
    @Override
    public void afterPropertiesSet() {
        validateConfiguredUrls();
        if (properties.hasDb()) {
            log.info("Database dialect: {}", dialect.getName());
        }
        if (guard.allowsNonLocalhost()) {
            log.warn("SPRINGLENS_ALLOW_NON_LOCALHOST=true: non-localhost targets are allowed.");
        }
        if (properties.getOauth2().isEnabled()) {
            log.info("OAuth2 browser authentication enabled (applyToActuator={}).",
                    properties.getOauth2().isApplyToActuator());
        }
    }

    /**
     * Validates the target, Actuator and (if configured) JDBC URLs with the guard.
     *
     * @throws SpringLensException code {@code INVALID_URL}, {@code NON_LOCALHOST_BLOCKED},
     *         {@code INVALID_JDBC_URL}, {@code UNSUPPORTED_DB}, {@code FORBIDDEN_JDBC_PARAM},
     *         {@code NON_LOCALHOST_DB_BLOCKED} or {@code OAUTH2_CONFIGURATION_ERROR}
     */
    public void validateConfiguredUrls() {
        guard.validateHttpUri(properties.getTargetBaseUrl(), "SPRINGLENS_TARGET_BASE_URL");
        guard.validateHttpUri(properties.getActuatorBaseUrl(), "SPRINGLENS_ACTUATOR_BASE_URL");
        if (properties.hasDb()) {
            guard.validateJdbcUrl(properties.getDbUrl());
        }
        OAuth2Support.validateConfiguration(properties.getOauth2(), guard);
    }
}
