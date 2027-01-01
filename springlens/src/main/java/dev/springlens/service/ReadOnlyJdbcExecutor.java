package dev.springlens.service;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.dialect.DatabaseDialect;

/**
 * Executes JDBC work in a strictly read-only transaction.
 *
 * <p>For each call: a new connection is opened (no pool), {@code setReadOnly(true)} and
 * {@code setAutoCommit(false)} are applied, {@code rollback()} is always invoked in a {@code finally},
 * then the connection is closed in an outer {@code finally}. Queries must set a timeout
 * (see {@link #QUERY_TIMEOUT_SECONDS}). The JDBC URL is re-validated at every call via
 * {@link LocalhostGuard} (defense-in-depth).</p>
 */
@Component
public class ReadOnlyJdbcExecutor {

    private static final Logger log = LoggerFactory.getLogger(ReadOnlyJdbcExecutor.class);

    /** Timeout (in seconds) applied to statements executed through this executor. */
    public static final int QUERY_TIMEOUT_SECONDS = 30;

    /** Maximum time (in seconds) to establish a JDBC connection. */
    public static final int CONNECT_TIMEOUT_SECONDS = 3;

    /** Maximum time (in seconds) to wait on a socket read. */
    public static final int SOCKET_TIMEOUT_SECONDS = 30;

/**
 * JDBC connection factory, injectable for tests.
 */
    @FunctionalInterface
    public interface ConnectionFactory {
        /**
         * Opens a JDBC connection.
         *
         * @param url validated JDBC URL
         * @param user user (empty string if not configured)
         * @param password password (empty string if not configured)
         * @return an open connection
         * @throws SQLException if the connection fails
         */
        Connection open(String url, String user, String password) throws SQLException;
    }

/**
 * JDBC work to execute on a read-only connection.
 *
 * @param <T> result type
 */
    @FunctionalInterface
    public interface SqlWork<T> {
        /**
         * Executes the work on the provided connection.
         *
         * @param connection connection set to read-only, auto-commit disabled
         * @return the work result
         * @throws Exception on failure (converted to {@link SpringLensException})
         */
        T apply(Connection connection) throws Exception;
    }

    private final SpringLensProperties properties;
    private final LocalhostGuard guard;
    private final DatabaseDialect dialect;
    private final ConnectionFactory connectionFactory;

    /**
     * Creates the production JDBC executor (connections via {@link DriverManager}, bounded by the dialect's
     * connect and socket timeout properties).
     *
     * @param properties SpringLens configuration (URL, user, password)
     * @param guard local scope guard
     * @param dialect active database dialect
     */
    @Autowired
    public ReadOnlyJdbcExecutor(SpringLensProperties properties, LocalhostGuard guard, DatabaseDialect dialect) {
        this.properties = properties;
        this.guard = guard;
        this.dialect = dialect;
        this.connectionFactory = (url, user, password) -> openWithDriverManager(url, user, password, dialect);
    }

    /**
     * Creates the production JDBC executor using the dialect carried by the guard.
     *
     * @param properties SpringLens configuration
     * @param guard local scope guard
     */
    public ReadOnlyJdbcExecutor(SpringLensProperties properties, LocalhostGuard guard) {
        this(properties, guard, guard.dialect());
    }

    /**
     * Creates a JDBC executor with a custom connection factory (for tests).
     *
     * @param properties SpringLens configuration
     * @param guard local scope guard
     * @param connectionFactory connection factory
     */
    public ReadOnlyJdbcExecutor(SpringLensProperties properties, LocalhostGuard guard,
            ConnectionFactory connectionFactory) {
        this.properties = properties;
        this.guard = guard;
        this.dialect = guard.dialect();
        this.connectionFactory = connectionFactory;
    }

    /**
     * Returns a stable key identifying the configured database (normalized URL and user), used to scope
     * cached catalogue snapshots. The password is never part of the key.
     *
     * @return the key, or {@code null} if no database is configured
     */
    public String cacheKey() {
        if (!properties.hasDb()) {
            return null;
        }
        String user = properties.getDbUser() == null ? "" : properties.getDbUser();
        return properties.getDbUrl().trim().toLowerCase(java.util.Locale.ROOT) + "|" + user;
    }

    /**
     * Returns the dialect used by this executor for error wording and driver properties.
     *
     * @return the active dialect
     */
    public DatabaseDialect dialect() {
        return dialect;
    }

/**
 * Executes JDBC work in a read-only transaction that is always rolled back.
 *
 * @param work work to execute on the connection
 * @param <T> result type
 * @return the result of {@code work}
 * @throws SpringLensException codes {@link ErrorCodes#DB_NOT_CONFIGURED},
 *         {@link ErrorCodes#DB_UNREACHABLE} on connection failure, or
 *         {@link ErrorCodes#DB_ERROR} on SQL error or operation failure
 */
    public <T> T execute(SqlWork<T> work) {
        if (!properties.hasDb()) {
            throw new SpringLensException(ErrorCodes.DB_NOT_CONFIGURED,
                    "SPRINGLENS_DB_URL is not configured; " + dialect.getName() + " tools are unavailable.",
                    "Set SPRINGLENS_DB_URL (for example " + dialect.getJdbcPrefix() + "//localhost/mydb), "
                            + "SPRINGLENS_DB_USER and SPRINGLENS_DB_PASSWORD.");
        }
        String url = properties.getDbUrl().trim();
        // Défense en profondeur : revalider à chaque appel, même si le démarrage l'a déjà fait.
        guard.validateJdbcUrl(url);
        String user = properties.getDbUser() == null ? "" : properties.getDbUser();
        String password = properties.getDbPassword() == null ? "" : properties.getDbPassword();

        Connection connection;
        try {
            connection = connectionFactory.open(url, user, password);
        }
        catch (SQLException ex) {
            throw new SpringLensException(ErrorCodes.DB_UNREACHABLE,
                    "Cannot connect to the " + dialect.getName() + " database (" + describeSqlException(ex) + ").",
                    "Check SPRINGLENS_DB_URL, SPRINGLENS_DB_USER and SPRINGLENS_DB_PASSWORD, and make sure the " + dialect.getName() + " server is running.",
                    ex);
        }
        if (connection == null) {
            throw new SpringLensException(ErrorCodes.DB_UNREACHABLE, "The JDBC driver did not return a connection.");
        }

        T result;
        try {
            // Rollback only makes sense once a transaction was opened; avoids spurious driver errors when
            // the connection failed during setup.
            boolean transactionOpened = false;
            try {
                connection.setReadOnly(true);
                connection.setAutoCommit(false);
                transactionOpened = true;
                result = work.apply(connection);
            }
            catch (SpringLensException ex) {
                throw ex;
            }
            catch (SQLException ex) {
                throw new SpringLensException(ErrorCodes.DB_ERROR, describeSqlException(ex),
                        "Check that the query is valid " + dialect.getName() + " SQL and that the configured user may read the objects.",
                        ex);
            }
            catch (Exception ex) {
                throw new SpringLensException(ErrorCodes.DB_ERROR,
                        "Database operation failed (" + ex.getClass().getSimpleName() + ").",
                        "Check the target database and SpringLens logs (stderr).", ex);
            }
            finally {
                // Unconditional rollback: nothing this executor does may ever be committed.
                if (transactionOpened) {
                    try {
                        connection.rollback();
                    }
                    catch (Exception ex) {
                        log.warn("JDBC rollback failed during read-only cleanup: {}", ex.getClass().getSimpleName());
                    }
                }
            }
        }
        finally {
            try {
                connection.close();
            }
            catch (Exception ex) {
                log.debug("Closing JDBC connection failed: {}", ex.getClass().getSimpleName());
            }
        }
        return result;
    }

/**
 * Opens a JDBC connection via the DriverManager.
 *
 * @param url JDBC URL
 * @param user user (may be null or empty)
 * @param password password (may be null; empty string used if null)
 * @return an open connection
 * @throws SQLException if the connection fails
 */
    private static Connection openWithDriverManager(String url, String user, String password,
            DatabaseDialect dialect) throws SQLException {
        DriverManager.setLoginTimeout(CONNECT_TIMEOUT_SECONDS);
        Properties info = new Properties();
        for (Map.Entry<String, String> entry
                : dialect.connectionTimeoutProperties(CONNECT_TIMEOUT_SECONDS, SOCKET_TIMEOUT_SECONDS).entrySet()) {
            info.setProperty(entry.getKey(), entry.getValue());
        }
        if (user != null && !user.isEmpty()) {
            info.setProperty("user", user);
            info.setProperty("password", password == null ? "" : password);
        }
        return DriverManager.getConnection(url, info);
    }

/**
 * Describes a JDBC SQL exception, masking sensitive content.
 *
 * @param ex SQL exception to describe
 * @return masked description (SQLState if available, capped at 500 characters)
 */
    private static String describeSqlException(SQLException ex) {
        StringBuilder sb = new StringBuilder();
        if (ex.getSQLState() != null && !ex.getSQLState().isBlank()) {
            sb.append("SQLState ").append(ex.getSQLState());
        }
        if (ex.getMessage() != null && !ex.getMessage().isBlank()) {
            if (sb.length() > 0) {
                sb.append(": ");
            }
            sb.append(ex.getMessage());
        }
        if (sb.length() == 0) {
            sb.append(ex.getClass().getSimpleName());
        }
        String masked = SecretMasker.maskText(sb.toString());
        return masked.length() > 500 ? masked.substring(0, 500) : masked;
    }
}
