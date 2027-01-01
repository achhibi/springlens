package dev.springlens.config;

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
}
