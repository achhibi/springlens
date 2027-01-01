package dev.springlens.security;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.DatabaseDialectResolver;
import dev.springlens.service.dialect.JdbcUrlInfo;
import dev.springlens.service.dialect.PostgresDialect;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Enforces the "local only" rule on target application HTTP(S) URLs and JDBC URLs.
 *
 * <p>Only {@code localhost} and {@code 127.0.0.1} hosts (a single host, never a list) are
 * accepted, unless {@code SPRINGLENS_ALLOW_NON_LOCALHOST} explicitly has the value {@code true}
 * (case-insensitive). Even when the guard is lifted, URLs containing identifiers,
 * a fragment, control characters, multiple hosts or the forbidden parameters of the dialect remain refused:
 * PostgreSQL connection redirection ({@code host}, {@code pghost}, {@code hosts}, {@code multihost},
 * {@code loadbalancehosts}, {@code targetservertype}) and class-loading factories; MySQL/MariaDB local file
 * loading, deserialization, interceptors, socket factories and {@code allowMultiQueries}; Oracle
 * {@code user/password@} credentials, TNS aliases, LDAP naming and descriptors with {@code ADDRESS_LIST},
 * {@code FAILOVER} or {@code LOAD_BALANCE}.</p>
 *
 * <p>The guard is invoked at startup ({@code StartupSecurityValidator}) and on every call
 * (HTTP clients and JDBC executor), so that a configuration change or internal redirect
 * can never bypass the scope.</p>
 *
 * <p>JDBC URL syntax (prefix, single host, port, forbidden parameters) is parsed by the
 * {@link DatabaseDialect} matching the URL scheme; the guard keeps the final decision on the host,
 * so the local-scope rule lives in exactly one place for every database.</p>
 */
public class LocalhostGuard {

    /** Displayed when a target is blocked due to a non-localhost host. */
    public static final String ALLOW_HINT =
            "Set SPRINGLENS_ALLOW_NON_LOCALHOST=true only if you really want to reach a non-localhost target.";

    private static final DatabaseDialectResolver RESOLVER = new DatabaseDialectResolver();

    private final boolean allowNonLocalhost;
    private final DatabaseDialect dialect;

    /**
     * Creates a local scope guard.
     *
     * @param allowNonLocalhost {@code true} to explicitly allow non-localhost hosts
     * @param dialect configured database dialect; JDBC URLs of another dialect are refused
     */
    public LocalhostGuard(boolean allowNonLocalhost, DatabaseDialect dialect) {
        this.allowNonLocalhost = allowNonLocalhost;
        this.dialect = dialect == null ? new PostgresDialect() : dialect;
    }

    /**
     * Creates a local scope guard with the default PostgreSQL dialect.
     *
     * @param allowNonLocalhost {@code true} to explicitly allow non-localhost hosts
     */
    public LocalhostGuard(boolean allowNonLocalhost) {
        this(allowNonLocalhost, new PostgresDialect());
    }

    /**
     * Creates a strict local scope guard with the default PostgreSQL dialect.
     */
    public LocalhostGuard() {
        this(false, new PostgresDialect());
    }

    /**
     * Creates a local scope guard with the default PostgreSQL dialect.
     *
     * @param allowNonLocalhost {@code true} to explicitly allow non-localhost hosts
     * @return a guard configured for PostgreSQL
     */
    public static LocalhostGuard withDefaultDialect(boolean allowNonLocalhost) {
        return new LocalhostGuard(allowNonLocalhost, new PostgresDialect());
    }

    /**
     * Indicates whether non-localhost hosts are explicitly allowed.
     *
     * @return {@code true} if the guard is lifted for non-localhost hosts
     */
    public boolean allowsNonLocalhost() {
        return allowNonLocalhost;
    }

    /**
     * Returns the configured database dialect.
     *
     * @return the dialect, never {@code null}
     */
    public DatabaseDialect dialect() {
        return dialect;
    }

    /**
     * Tests whether a host name is among the allowed local hosts ({@code localhost} or
     * {@code 127.0.0.1}, case-insensitive for {@code localhost} only).
     *
     * @param host host name to test, possibly {@code null}
     * @return {@code true} if the host is local
     */
    public static boolean isLocalHostName(String host) {
        return host != null && (host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1"));
    }

    /**
     * Validates a basic HTTP(S) URL or a request URI.
     *
     * @param url URL to validate
     * @param label readable URL name, used in error messages
     * @return the parsed URI
     * @throws SpringLensException code {@link ErrorCodes#INVALID_URL} if the URL is empty, malformed,
     *         a different scheme, contains identifiers, a fragment, a missing host or an invalid port;
     *         code {@link ErrorCodes#NON_LOCALHOST_BLOCKED} if the host is non-localhost and the guard is active
     */
    public URI validateHttpUri(String url, String label) {
        if (url == null || url.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_URL, label + " is empty.");
        }
        String trimmed = url.trim();
        URI uri;
        try {
            uri = new URI(trimmed);
        }
        catch (URISyntaxException ex) {
            throw new SpringLensException(ErrorCodes.INVALID_URL, label + " is not a valid URL: " + ex.getReason());
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new SpringLensException(ErrorCodes.INVALID_URL, label + " must use http or https.");
        }
        if (uri.getRawUserInfo() != null) {
            throw new SpringLensException(ErrorCodes.INVALID_URL, label + " must not contain credentials (user:password@host).");
        }
        if (uri.getRawFragment() != null) {
            throw new SpringLensException(ErrorCodes.INVALID_URL, label + " must not contain a fragment (#...).");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_URL, label + " has no valid host.");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) {
            throw new SpringLensException(ErrorCodes.INVALID_URL, label + " has an invalid port.");
        }
        if (!allowNonLocalhost && !isLocalHostName(host)) {
            throw new SpringLensException(ErrorCodes.NON_LOCALHOST_BLOCKED,
                    label + " points to non-local host '" + host + "' (only localhost and 127.0.0.1 are allowed).",
                    ALLOW_HINT);
        }
        return uri;
    }

    /**
     * Validates a JDBC URL: scheme, syntax (delegated to the dialect of the URL scheme), forbidden
     * parameters and host scope.
     *
     * @param jdbcUrl JDBC URL to validate
     * @throws SpringLensException code {@link ErrorCodes#UNSUPPORTED_DB} if the scheme is not supported,
     *         {@link ErrorCodes#INVALID_JDBC_URL} if the URL is malformed or does not match the configured dialect,
     *         {@link ErrorCodes#FORBIDDEN_JDBC_PARAM} if it contains a forbidden parameter,
     *         or {@link ErrorCodes#NON_LOCALHOST_DB_BLOCKED} if the host is non-localhost and the guard is active
     */
    public void validateJdbcUrl(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_JDBC_URL, "SPRINGLENS_DB_URL is empty.");
        }
        String trimmed = jdbcUrl.trim();
        if (trimmed.startsWith("postgresql://")) {
            throw new SpringLensException(ErrorCodes.INVALID_JDBC_URL,
                    "SPRINGLENS_DB_URL must use the jdbc:postgresql: prefix.",
                    "Use jdbc:postgresql:... instead of postgresql://...");
        }
        DatabaseDialect urlDialect = RESOLVER.findByJdbcUrl(trimmed).orElseThrow(() -> new SpringLensException(
                ErrorCodes.UNSUPPORTED_DB, "Only PostgreSQL, MySQL, MariaDB and Oracle JDBC URLs are supported."));
        // The dialect is fixed at startup from the configured URL: a URL of another database would be
        // handled with the wrong catalog SQL and explain strategy, so it is refused rather than guessed.
        if (!urlDialect.getName().equals(dialect.getName())) {
            throw new SpringLensException(ErrorCodes.INVALID_JDBC_URL,
                    "SPRINGLENS_DB_URL must use the JDBC prefix of the configured database dialect ("
                            + dialect.getName() + ").",
                    "Use " + dialect.getJdbcPrefix() + "... or restart SpringLens so that the dialect is detected "
                            + "from SPRINGLENS_DB_URL.");
        }
        JdbcUrlInfo info = urlDialect.parseJdbcUrl(trimmed);
        // A missing host means the driver connects to localhost (e.g. jdbc:postgresql:app).
        if (!info.implicitLocalhost() && !allowNonLocalhost && !isLocalHostName(info.host())) {
            String host = info.host().toLowerCase(Locale.ROOT);
            throw new SpringLensException(ErrorCodes.NON_LOCALHOST_DB_BLOCKED,
                    "SPRINGLENS_DB_URL points to non-local host '" + host
                            + "' (only localhost and 127.0.0.1 are allowed).",
                    ALLOW_HINT);
        }
    }
}
