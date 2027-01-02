package dev.springlens.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * SpringLens configuration, bound to the {@code SPRINGLENS_*} environment variables
 * (see {@code application.yml}).
 *
 * <p>The database password is deliberately kept out of every output: the class does not override
 * {@code toString()} and no method logs {@link #getDbPassword()}.</p>
 */
@ConfigurationProperties(prefix = "springlens")
public class SpringLensProperties {

    /**
     * Creates a configuration with default values (then bound by Spring Boot).
     */
    public SpringLensProperties() {
    }

    private String targetBaseUrl = "http://localhost:8080";
    private String actuatorBaseUrl = "http://localhost:8080/actuator";
    private String dbUrl = "";
    private String dbUser = "";
    private String dbPassword = "";
    private String database = "auto";
    private String logFile = "";
    private String allowNonLocalhost = "false";
    private final OAuth2 oauth2 = new OAuth2();

    /**
     * Base URL of the target application (default {@code http://localhost:8080}).
     *
     * @return the raw base URL
     */
    public String getTargetBaseUrl() {
        return targetBaseUrl;
    }

    /**
     * Sets the base URL of the target application.
     *
     * @param targetBaseUrl base URL (http or https)
     */
    public void setTargetBaseUrl(String targetBaseUrl) {
        this.targetBaseUrl = targetBaseUrl;
    }

    /**
     * Actuator base URL (default {@code http://localhost:8080/actuator}).
     *
     * @return the raw Actuator base URL
     */
    public String getActuatorBaseUrl() {
        return actuatorBaseUrl;
    }

    /**
     * Sets the Actuator base URL.
     *
     * @param actuatorBaseUrl Actuator base URL (http or https)
     */
    public void setActuatorBaseUrl(String actuatorBaseUrl) {
        this.actuatorBaseUrl = actuatorBaseUrl;
    }

    /**
     * JDBC URL of the database (empty when database tools are disabled).
     *
     * @return the raw JDBC URL, never {@code null} after Spring binding
     */
    public String getDbUrl() {
        return dbUrl;
    }

    /**
     * Sets the JDBC URL.
     *
     * @param dbUrl URL starting with {@code jdbc:postgresql:}, {@code jdbc:mysql:}, {@code jdbc:mariadb:} or
     *        {@code jdbc:oracle:thin:}
     */
    public void setDbUrl(String dbUrl) {
        this.dbUrl = dbUrl;
    }

    /**
     * Database user.
     *
     * @return the user name
     */
    public String getDbUser() {
        return dbUser;
    }

    /**
     * Sets the database user.
     *
     * @param dbUser user name
     */
    public void setDbUser(String dbUser) {
        this.dbUser = dbUser;
    }

    /**
     * Database password. This value must never be logged or returned.
     *
     * @return the password
     */
    public String getDbPassword() {
        return dbPassword;
    }

    /**
     * Sets the database password.
     *
     * @param dbPassword password
     */
    public void setDbPassword(String dbPassword) {
        this.dbPassword = dbPassword;
    }

    /**
     * Raw value of {@code SPRINGLENS_DATABASE}: {@code auto} (default, detected from the JDBC URL scheme with a
     * PostgreSQL fallback) or one of {@code postgresql}, {@code mysql}, {@code mariadb}, {@code oracle}.
     *
     * @return the raw value
     */
    public String getDatabase() {
        return database;
    }

    /**
     * Sets the raw value of {@code SPRINGLENS_DATABASE}.
     *
     * @param database {@code auto} or a dialect name
     */
    public void setDatabase(String database) {
        this.database = database;
    }

    /**
     * Path of the target application's log file (empty when SQL tracing is disabled).
     *
     * @return the raw path
     */
    public String getLogFile() {
        return logFile;
    }

    /**
     * Sets the path of the target application's log file.
     *
     * @param logFile log file path
     */
    public void setLogFile(String logFile) {
        this.logFile = logFile;
    }

    /**
     * Raw value of {@code SPRINGLENS_ALLOW_NON_LOCALHOST}. Stored as a string so that only the literal
     * {@code "true"} is accepted (see {@link #isAllowNonLocalhost()}).
     *
     * @return the raw value
     */
    public String getAllowNonLocalhost() {
        return allowNonLocalhost;
    }

    /**
     * Sets the raw value of {@code SPRINGLENS_ALLOW_NON_LOCALHOST}.
     *
     * @param allowNonLocalhost raw value
     */
    public void setAllowNonLocalhost(String allowNonLocalhost) {
        this.allowNonLocalhost = allowNonLocalhost;
    }

    /**
     * Indicates whether non-localhost targets are explicitly authorized. Only the value
     * {@code "true"} (case-insensitive, leading/trailing whitespace tolerated) lifts the guard;
     * {@code "1"}, {@code "yes"}, {@code "on"} or any other value keeps the guard active.
     *
     * @return {@code true} only if the variable explicitly equals {@code true}
     */
    public boolean isAllowNonLocalhost() {
        return allowNonLocalhost != null && "true".equalsIgnoreCase(allowNonLocalhost.trim());
    }

    /**
     * Indicates whether a JDBC URL is configured.
     *
     * @return {@code true} if {@link #getDbUrl()} is neither {@code null} nor blank
     */
    public boolean hasDb() {
        return dbUrl != null && !dbUrl.isBlank();
    }

    /**
     * Indicates whether a log file is configured.
     *
     * @return {@code true} if {@link #getLogFile()} is neither {@code null} nor blank
     */
    public boolean hasLogFile() {
        return logFile != null && !logFile.isBlank();
    }

    /**
     * Returns the target base URL without surrounding spaces or trailing slash.
     *
     * @return the normalized URL (empty string if not configured)
     */
    public String normalizedTargetBaseUrl() {
        return stripTrailingSlashes(targetBaseUrl == null ? "" : targetBaseUrl.trim());
    }

    /**
     * Returns the Actuator base URL without surrounding spaces or trailing slash.
     *
     * @return the normalized URL (empty string if not configured)
     */
    public String normalizedActuatorBaseUrl() {
        return stripTrailingSlashes(actuatorBaseUrl == null ? "" : actuatorBaseUrl.trim());
    }

    private static String stripTrailingSlashes(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    /**
     * OAuth2 client configuration for optional browser-based Authorization Code + PKCE
     * authentication toward a Keycloak-compatible authorization server.
     *
     * <p>Authentication is disabled by default. The client secret, when configured, is used only
     * in the token request form and is never logged or returned.</p>
     *
     * @return the OAuth2 configuration, never {@code null}
     */
    public OAuth2 getOauth2() {
        return oauth2;
    }

    /**
     * Optional OAuth2 Authorization Code + PKCE client settings bound to {@code springlens.oauth2.*}.
     */
    public static class OAuth2 {

        private boolean enabled = false;
        private String authorizationUri = "";
        private String tokenUri = "";
        private String clientId = "";
        private String clientSecret = "";
        private String scopes = "";
        private String redirectUri = "http://127.0.0.1:8765/callback";
        private Duration authorizationTimeout = Duration.ofMinutes(2);
        private boolean applyToActuator = false;

        /**
         * Creates a disabled OAuth2 configuration.
         */
        public OAuth2() {
        }

        /**
         * Indicates whether browser-based OAuth2 authentication is enabled.
         *
         * @return {@code true} when enabled
         */
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Enables or disables browser-based OAuth2 authentication.
         *
         * @param enabled {@code true} to enable
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * Authorization endpoint URL (for example Keycloak's
         * {@code /realms/{realm}/protocol/openid-connect/auth}).
         *
         * @return the raw authorization endpoint URL
         */
        public String getAuthorizationUri() {
            return authorizationUri;
        }

        /**
         * Sets the authorization endpoint URL.
         *
         * @param authorizationUri authorization endpoint URL
         */
        public void setAuthorizationUri(String authorizationUri) {
            this.authorizationUri = authorizationUri;
        }

        /**
         * Token endpoint URL (for example Keycloak's
         * {@code /realms/{realm}/protocol/openid-connect/token}).
         *
         * @return the raw token endpoint URL
         */
        public String getTokenUri() {
            return tokenUri;
        }

        /**
         * Sets the token endpoint URL.
         *
         * @param tokenUri token endpoint URL
         */
        public void setTokenUri(String tokenUri) {
            this.tokenUri = tokenUri;
        }

        /**
         * OAuth2 client identifier.
         *
         * @return the client ID
         */
        public String getClientId() {
            return clientId;
        }

        /**
         * Sets the OAuth2 client identifier.
         *
         * @param clientId client ID
         */
        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        /**
         * Optional client secret for a confidential client. Never logged or returned.
         *
         * @return the client secret (empty for a public PKCE client)
         */
        public String getClientSecret() {
            return clientSecret;
        }

        /**
         * Sets the optional client secret.
         *
         * @param clientSecret client secret
         */
        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

        /**
         * Space-separated OAuth2 scopes sent in the authorization request (optional).
         *
         * @return the raw scope string
         */
        public String getScopes() {
            return scopes;
        }

        /**
         * Sets the space-separated OAuth2 scopes.
         *
         * @param scopes scope string
         */
        public void setScopes(String scopes) {
            this.scopes = scopes;
        }

        /**
         * Loopback redirect URI with an explicit {@code 127.0.0.1} host and port. It must be
         * registered verbatim in the authorization server client configuration.
         *
         * @return the raw redirect URI
         */
        public String getRedirectUri() {
            return redirectUri;
        }

        /**
         * Sets the loopback redirect URI.
         *
         * @param redirectUri redirect URI such as {@code http://127.0.0.1:8765/callback}
         */
        public void setRedirectUri(String redirectUri) {
            this.redirectUri = redirectUri;
        }

        /**
         * Maximum time to wait for the user to complete authentication in the browser.
         *
         * @return the authorization timeout
         */
        public Duration getAuthorizationTimeout() {
            return authorizationTimeout;
        }

        /**
         * Sets the maximum time to wait for browser authentication.
         *
         * @param authorizationTimeout positive timeout
         */
        public void setAuthorizationTimeout(Duration authorizationTimeout) {
            this.authorizationTimeout = authorizationTimeout;
        }

        /**
         * Indicates whether the same OAuth2 access token is also sent to Actuator calls.
         * Disabled by default so an open Actuator is not affected by a bearer token it does not
         * expect.
         *
         * @return {@code true} to send the bearer token to Actuator
         */
        public boolean isApplyToActuator() {
            return applyToActuator;
        }

        /**
         * Enables or disables sending the bearer token to Actuator calls.
         *
         * @param applyToActuator {@code true} to authenticate Actuator calls too
         */
        public void setApplyToActuator(boolean applyToActuator) {
            this.applyToActuator = applyToActuator;
        }

        /**
         * Indicates whether a client secret is configured.
         *
         * @return {@code true} if a non-blank client secret is configured
         */
        public boolean hasClientSecret() {
            return clientSecret != null && !clientSecret.isBlank();
        }
    }
}
