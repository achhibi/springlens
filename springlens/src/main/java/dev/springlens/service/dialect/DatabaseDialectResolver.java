package dev.springlens.service.dialect;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Single place that maps configuration to a {@link DatabaseDialect}.
 *
 * <p>Resolution order: an explicit {@code springlens.database} value ({@code SPRINGLENS_DATABASE}) if set,
 * otherwise the JDBC URL scheme, otherwise PostgreSQL. An explicit value that contradicts the URL scheme is a
 * configuration error rather than something to guess about.</p>
 *
 * <p>Instances are immutable and thread-safe.</p>
 */
public final class DatabaseDialectResolver {

    /** Configuration value meaning "detect from the JDBC URL". */
    public static final String AUTO = "auto";

    private final List<DatabaseDialect> dialects;
    private final DatabaseDialect defaultDialect;

    /**
     * Creates a resolver knowing PostgreSQL (default), MySQL, MariaDB and Oracle.
     */
    public DatabaseDialectResolver() {
        this(List.of(new PostgresDialect(), new MySqlDialect(), new MariaDbDialect(), new OracleDialect()));
    }

    /**
     * Creates a resolver over the given dialects; the first one is the default.
     *
     * @param dialects known dialects, non-empty, with distinct names and non-overlapping prefixes
     * @throws IllegalArgumentException if the list is empty
     */
    public DatabaseDialectResolver(List<DatabaseDialect> dialects) {
        if (dialects == null || dialects.isEmpty()) {
            throw new IllegalArgumentException("At least one dialect is required.");
        }
        this.dialects = List.copyOf(dialects);
        this.defaultDialect = this.dialects.get(0);
    }

    /**
     * Returns the dialect used when nothing is configured.
     *
     * @return the default dialect (PostgreSQL with the no-argument constructor)
     */
    public DatabaseDialect defaultDialect() {
        return defaultDialect;
    }

    /**
     * Returns the known dialects, default first.
     *
     * @return the immutable list of dialects
     */
    public List<DatabaseDialect> dialects() {
        return dialects;
    }

    /**
     * Finds the dialect whose JDBC prefix matches the URL.
     *
     * @param jdbcUrl JDBC URL, possibly {@code null}
     * @return the matching dialect, or empty if the scheme is unknown
     */
    public Optional<DatabaseDialect> findByJdbcUrl(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return Optional.empty();
        }
        return dialects.stream().filter(d -> d.supportsJdbcUrl(jdbcUrl)).findFirst();
    }

    /**
     * Finds a dialect by name, ignoring case and surrounding spaces.
     *
     * @param name dialect name, possibly {@code null}
     * @return the matching dialect, or empty
     */
    public Optional<DatabaseDialect> findByName(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String normalized = name.trim().toLowerCase(Locale.ROOT);
        return dialects.stream().filter(d -> d.getName().equals(normalized)).findFirst();
    }

    /**
     * Resolves the dialect from the JDBC URL only, falling back to the default dialect. An unknown scheme is
     * reported later by the URL validation ({@code UNSUPPORTED_DB}).
     *
     * @param jdbcUrl JDBC URL, possibly {@code null} or blank
     * @return the resolved dialect, never {@code null}
     */
    public DatabaseDialect resolve(String jdbcUrl) {
        return findByJdbcUrl(jdbcUrl).orElse(defaultDialect);
    }

    /**
     * Resolves the dialect from the explicit configuration and the JDBC URL.
     *
     * @param configuredDatabase value of {@code springlens.database}: blank or {@value #AUTO} to detect, or a
     *        dialect name
     * @param jdbcUrl JDBC URL, possibly {@code null} or blank
     * @return the resolved dialect, never {@code null}
     * @throws SpringLensException code {@link ErrorCodes#UNSUPPORTED_DB} if the configured name is unknown,
     *         code {@link ErrorCodes#INVALID_JDBC_URL} if it contradicts a recognised URL scheme
     */
    public DatabaseDialect resolve(String configuredDatabase, String jdbcUrl) {
        if (configuredDatabase == null || configuredDatabase.isBlank()
                || AUTO.equalsIgnoreCase(configuredDatabase.trim())) {
            return resolve(jdbcUrl);
        }
        DatabaseDialect configured = findByName(configuredDatabase).orElseThrow(() -> new SpringLensException(
                ErrorCodes.UNSUPPORTED_DB,
                "SPRINGLENS_DATABASE '" + configuredDatabase.trim() + "' is not a supported database.",
                "Use one of: auto, " + String.join(", ", dialects.stream().map(DatabaseDialect::getName).toList()) + "."));
        Optional<DatabaseDialect> fromUrl = findByJdbcUrl(jdbcUrl);
        if (fromUrl.isPresent() && !fromUrl.get().getName().equals(configured.getName())) {
            throw new SpringLensException(ErrorCodes.INVALID_JDBC_URL,
                    "SPRINGLENS_DATABASE is '" + configured.getName() + "' but SPRINGLENS_DB_URL is a "
                            + fromUrl.get().getName() + " URL.",
                    "Use a " + configured.getJdbcPrefix() + " URL, or set SPRINGLENS_DATABASE=auto.");
        }
        return configured;
    }
}
