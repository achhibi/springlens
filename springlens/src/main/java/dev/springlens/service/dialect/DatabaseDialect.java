package dev.springlens.service.dialect;

import dev.springlens.SpringLensException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Service provider interface grouping everything that differs between the supported database systems.
 *
 * <p>An implementation is stateless and thread-safe. It knows:</p>
 * <ul>
 *   <li>its identity and the JDBC URLs it handles ({@link #getName()}, {@link #supportsJdbcUrl(String)});</li>
 *   <li>how to parse and syntactically validate a JDBC URL, including the query parameters that are never
 *       allowed ({@link #parseJdbcUrl(String)}, {@link #forbiddenJdbcQueryKeys()}). The local-scope decision on
 *       the parsed host stays in {@code LocalhostGuard};</li>
 *   <li>the driver-specific connection timeout properties ({@link #connectionTimeoutProperties(int, int)});</li>
 *   <li>the read-only catalog, statistics, activity, blocking and top-queries SQL, and how to recognise a missing
 *       view or an insufficient privilege so that callers can degrade gracefully
 *       ({@link #isObjectUnavailable(SQLException)});</li>
 *   <li>how to obtain an execution plan ({@link #explainCommand(String, boolean)});</li>
 *   <li>its lexical rules and side-effect functions ({@link #lexerRules()}, {@link #isDangerousFunction(String)}).</li>
 * </ul>
 *
 * <p>Every SQL string returned by a dialect is a constant: identifiers and filters supplied by MCP clients are
 * never concatenated into it. Where a query takes a value (for instance the top-queries limit), it uses a
 * {@code ?} placeholder documented on the method and bound with a {@code PreparedStatement}.</p>
 */
public interface DatabaseDialect {

    /** Label used for the configured JDBC URL in error messages. */
    String DB_URL_LABEL = "SPRINGLENS_DB_URL";

    /**
     * Stable lower-case dialect name, also accepted as the {@code springlens.database} configuration value.
     *
     * @return {@code postgresql}, {@code mysql}, {@code mariadb} or {@code oracle}
     */
    String getName();

    /**
     * JDBC URL prefix handled by this dialect.
     *
     * @return the prefix, for instance {@code jdbc:postgresql:}
     */
    String getJdbcPrefix();

    /**
     * Indicates whether the JDBC URL belongs to this dialect (prefix match only, no validation).
     *
     * @param jdbcUrl JDBC URL, possibly {@code null}
     * @return {@code true} if the trimmed URL starts with {@link #getJdbcPrefix()}
     */
    default boolean supportsJdbcUrl(String jdbcUrl) {
        return jdbcUrl != null && jdbcUrl.trim().startsWith(getJdbcPrefix());
    }

    /**
     * Parses and syntactically validates a JDBC URL of this dialect.
     *
     * <p>Rejects control characters, fragments, embedded credentials, multiple hosts, invalid ports, driver
     * URL forms whose target host cannot be verified and any parameter of {@link #forbiddenJdbcQueryKeys()}.
     * It does <strong>not</strong> decide whether the host is local: that is {@code LocalhostGuard}'s job.</p>
     *
     * @param jdbcUrl JDBC URL to parse
     * @return the parsed URL
     * @throws SpringLensException code {@code INVALID_JDBC_URL} if the URL is malformed or not of this dialect,
     *         code {@code FORBIDDEN_JDBC_PARAM} if it contains a forbidden query parameter
     */
    JdbcUrlInfo parseJdbcUrl(String jdbcUrl);

    /**
     * Indicates whether the JDBC URL is syntactically valid for this dialect.
     *
     * @param jdbcUrl JDBC URL to test
     * @return {@code true} if {@link #parseJdbcUrl(String)} accepts it
     */
    default boolean validateJdbcUrl(String jdbcUrl) {
        try {
            parseJdbcUrl(jdbcUrl);
            return true;
        }
        catch (SpringLensException ex) {
            return false;
        }
    }

    /**
     * Query parameter keys that are always refused, in normalized form (lower case, without {@code _} and
     * {@code -}). They either redirect the connection to another host, embed credentials, or enable dangerous
     * driver features (local file loading, custom socket factories, deserialization).
     *
     * @return the immutable set of normalized forbidden keys
     */
    Set<String> forbiddenJdbcQueryKeys();

    /**
     * Driver-specific connection properties bounding the connect and socket read times.
     *
     * @param connectTimeoutSeconds maximum time to establish the connection, in seconds (strictly positive)
     * @param socketTimeoutSeconds maximum time to wait on a socket read, in seconds (strictly positive)
     * @return the immutable properties to pass to the driver
     */
    Map<String, String> connectionTimeoutProperties(int connectTimeoutSeconds, int socketTimeoutSeconds);

    /**
     * Query listing the columns of user base tables, ordered by schema, table and column position. No parameter.
     *
     * @return the read-only SQL
     */
    String getSchemaLoadSql();

    /**
     * Query returning per-table statistics for user tables. No parameter.
     *
     * @return the read-only SQL
     */
    String getStatsTablesSql();

    /**
     * Query returning per-index statistics for user tables. No parameter.
     *
     * @return the read-only SQL
     */
    String getStatsIndexesSql();

    /**
     * Query returning the other client sessions that are active or hold an open transaction. No parameter.
     *
     * @return the read-only SQL
     */
    String getActivitySql();

    /**
     * Query returning blocked/blocking session pairs with columns {@code blocked_pid}, {@code blocking_pid},
     * {@code blocked_mode}, {@code blocking_mode}, {@code lock_type}, {@code blocked_query}, {@code blocking_query}.
     * No parameter.
     *
     * @return the read-only SQL
     */
    String getBlockingSql();

    /**
     * Query returning one row and one column that is truthy ({@code true} or non-zero) when the top-queries
     * source ({@code pg_stat_statements}, {@code performance_schema} digests, {@code v$sqlstats}) is usable.
     * A missing view or privilege may also surface as an exception recognised by
     * {@link #isObjectUnavailable(SQLException)}. No parameter.
     *
     * @return the read-only SQL
     */
    String getTopQueriesAvailabilitySql();

    /**
     * Query returning the most expensive normalized statements ordered by total execution time descending, with
     * columns {@code query_id}, {@code query}, {@code calls}, {@code total_exec_time_ms}, {@code mean_exec_time_ms}
     * and {@code rows_returned}. Takes exactly one {@code ?} parameter: the maximum number of rows.
     *
     * @return the read-only SQL
     */
    String getTopQueriesSql();

    /**
     * Indicates whether an error means that a view, table or function is missing or not accessible with the
     * current privileges (extension not installed, {@code performance_schema} disabled, no grant on dynamic views),
     * as opposed to a genuine failure.
     *
     * @param error JDBC error, possibly {@code null}
     * @return {@code true} if the caller should report the feature as unavailable instead of failing
     */
    boolean isObjectUnavailable(SQLException error);

    /**
     * Builds the statements producing the execution plan of an already validated read-only query.
     *
     * @param validatedSql query accepted by the read-only validator, without trailing semicolon
     * @param analyze {@code true} to request actual execution statistics (the query is then executed, always in
     *        a read-only transaction that is rolled back); ignored by dialects where
     *        {@link #supportsExplainAnalyze()} is {@code false}
     * @return the explain command
     */
    ExplainCommand explainCommand(String validatedSql, boolean analyze);

    /**
     * Indicates whether the dialect can return actual execution statistics.
     *
     * @return {@code true} if {@code explainCommand(sql, true)} produces measured statistics
     */
    boolean supportsExplainAnalyze();

    /**
     * Indicates whether buffer/block statistics are part of the analyzed plan.
     *
     * @return {@code true} only for PostgreSQL {@code BUFFERS}
     */
    boolean supportsExplainAnalyzeBuffers();

    /**
     * Indicates whether obtaining a plan writes to a plan table, which requires a transaction that is not
     * declared read-only at the server level (Oracle {@code EXPLAIN PLAN} inserts into {@code PLAN_TABLE}). The
     * caller must still roll the transaction back.
     *
     * @return {@code true} if the explain step performs a (rolled-back) write
     */
    default boolean explainWritesPlanTable() {
        return false;
    }

    /**
     * Lexical rules of the dialect.
     *
     * @return the rules, never {@code null}
     */
    LexerRules lexerRules();

    /**
     * Indicates whether a function call has side effects (sleep, locks, file or network access, sequence
     * mutation, session termination, dynamic SQL) and must therefore be refused in a read-only query.
     * Qualified names ({@code schema.function}, {@code package.procedure}) are accepted; quoting and case are
     * ignored.
     *
     * @param functionName function name as written in the query, possibly qualified or {@code null}
     * @return {@code true} if the function is forbidden
     */
    boolean isDangerousFunction(String functionName);

    /**
     * Indicates whether a qualified name referenced <em>without</em> parentheses has side effects. Some databases
     * evaluate such references as calls: Oracle invokes parameterless package functions
     * ({@code utl_inaddr.get_host_address}) and increments a sequence on {@code my_seq.NEXTVAL}.
     *
     * @param qualifiedName dotted name as written in the query (at least two segments), possibly {@code null}
     * @return {@code true} if the reference must be refused; {@code false} by default
     */
    default boolean isDangerousReference(String qualifiedName) {
        return false;
    }

    /**
     * Normalizes a SQL statement for aggregation (literals replaced by {@code ?}, lower case, collapsed spaces).
     *
     * @param sql raw SQL, possibly {@code null}
     * @return the normalized SQL, empty if the input is {@code null} or blank
     */
    String normalizeSql(String sql);

    /**
     * Extracts the leading key columns of an index definition, in order, stopping at the first expression.
     *
     * @param indexDefinition index DDL as returned by the catalog, possibly {@code null}
     * @return the key columns (never {@code null})
     */
    List<String> parseIndexKeyColumns(String indexDefinition);

    /**
     * Indicates whether an index supports a foreign key: its N leading key columns are exactly the N foreign key
     * columns (in any order), and the index is not partial.
     *
     * @param indexDefinition index DDL, possibly {@code null}
     * @param fkColumns foreign key source columns, possibly {@code null}
     * @return {@code true} if the index supports the foreign key
     */
    boolean supportsForeignKey(String indexDefinition, List<String> fkColumns);
}
