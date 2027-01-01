package dev.springlens.service.dialect;

import dev.springlens.service.DbSchemaAnalyzer;
import dev.springlens.service.SqlNormalizer;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PostgreSQL dialect (default). Plans come from {@code EXPLAIN (FORMAT JSON)} or
 * {@code EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)}; top queries come from the {@code pg_stat_statements}
 * extension (PostgreSQL 13+ column names).
 */
public class PostgresDialect implements DatabaseDialect {

    /** Dialect name. */
    public static final String NAME = "postgresql";

    /** JDBC prefix. */
    public static final String JDBC_PREFIX = "jdbc:postgresql:";

    /**
     * Normalized forbidden query keys: host redirection (invariant of {@code LocalhostGuard}), credentials, and
     * PgJDBC extension points that load arbitrary classes or write files.
     */
    private static final Set<String> FORBIDDEN_JDBC_QUERY_KEYS = Set.of(
            "host", "pghost", "hosts", "multihost", "loadbalancehosts", "targetservertype",
            "password",
            "socketfactory", "socketfactoryarg", "sslfactory", "sslfactoryarg", "sslhostnameverifier",
            "sslpasswordcallback", "authenticationpluginclassname", "loggerfile");

    /** Upper-case names of side-effect functions (kept aligned with {@code ReadOnlySqlValidator}). */
    private static final Set<String> DANGEROUS_FUNCTIONS = Set.of(
            "NEXTVAL", "SETVAL", "PG_TERMINATE_BACKEND", "PG_CANCEL_BACKEND",
            "PG_RELOAD_CONF", "PG_ROTATE_LOGFILE", "PG_SWITCH_WAL",
            "PG_CREATE_RESTORE_POINT", "PG_START_BACKUP", "PG_STOP_BACKUP", "PG_BACKUP_START", "PG_BACKUP_STOP",
            "PG_STAT_RESET", "PG_STAT_RESET_SHARED", "PG_STAT_RESET_SINGLE_TABLE_COUNTERS",
            "PG_STAT_RESET_SINGLE_FUNCTION_COUNTERS", "PG_STAT_STATEMENTS_RESET",
            "LO_IMPORT", "LO_EXPORT", "LO_UNLINK", "LO_CREATE", "LO_CREAT", "LO_PUT", "LO_FROM_BYTEA",
            "DBLINK", "DBLINK_EXEC", "DBLINK_CONNECT", "DBLINK_SEND_QUERY",
            "PG_READ_FILE", "PG_READ_BINARY_FILE", "PG_LS_DIR", "PG_STAT_FILE",
            "PG_FILE_WRITE", "PG_FILE_RENAME", "PG_FILE_UNLINK",
            "PG_ADVISORY_LOCK", "PG_ADVISORY_XACT_LOCK", "PG_ADVISORY_LOCK_SHARED", "PG_ADVISORY_XACT_LOCK_SHARED",
            "PG_TRY_ADVISORY_LOCK", "PG_TRY_ADVISORY_XACT_LOCK", "PG_TRY_ADVISORY_LOCK_SHARED",
            "PG_TRY_ADVISORY_XACT_LOCK_SHARED",
            "PG_NOTIFY", "PG_LOGICAL_EMIT_MESSAGE", "PG_PROMOTE",
            "PG_SLEEP", "PG_SLEEP_FOR", "PG_SLEEP_UNTIL", "SET_CONFIG");

    /** undefined_table, undefined_function, insufficient_privilege, object_not_in_prerequisite_state, invalid_schema_name. */
    private static final Set<String> UNAVAILABLE_SQL_STATES = Set.of("42P01", "42883", "42501", "55000", "3F000");

    private static final String SCHEMA_SQL = """
            SELECT c.table_schema, c.table_name, c.column_name, c.data_type, c.udt_name,
                   c.character_maximum_length, c.numeric_precision, c.numeric_scale,
                   c.is_nullable, c.column_default
            FROM information_schema.columns c
            JOIN information_schema.tables t
              ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE t.table_type = 'BASE TABLE'
              AND c.table_schema NOT IN ('pg_catalog', 'information_schema')
              AND c.table_schema NOT LIKE 'pg\\_toast%'
              AND c.table_schema NOT LIKE 'pg\\_temp%'
            ORDER BY c.table_schema, c.table_name, c.ordinal_position
            """;

    private static final String STATS_TABLES_SQL = """
            SELECT schemaname, relname, seq_scan, seq_tup_read, idx_scan, idx_tup_fetch,
                   n_live_tup, n_dead_tup, n_mod_since_analyze,
                   last_vacuum, last_autovacuum, last_analyze, last_autoanalyze,
                   pg_total_relation_size(relid) AS total_bytes,
                   pg_relation_size(relid) AS table_bytes,
                   pg_indexes_size(relid) AS index_bytes
            FROM pg_stat_user_tables
            ORDER BY schemaname, relname
            """;

    private static final String STATS_INDEXES_SQL = """
            SELECT s.schemaname, s.relname AS tablename, s.indexrelname,
                   s.idx_scan, s.idx_tup_read, s.idx_tup_fetch,
                   pg_relation_size(s.indexrelid) AS index_bytes,
                   ix.indisunique, ix.indisprimary
            FROM pg_stat_user_indexes s
            JOIN pg_index ix ON ix.indexrelid = s.indexrelid
            ORDER BY s.schemaname, s.relname, s.indexrelname
            """;

    private static final String ACTIVITY_SQL = """
            SELECT pid, datname, usename, application_name, client_addr::text AS client_addr, state,
                   wait_event_type, wait_event,
                   CASE WHEN state = 'active'
                        THEN EXTRACT(EPOCH FROM (clock_timestamp() - query_start)) * 1000
                        ELSE EXTRACT(EPOCH FROM (clock_timestamp() - xact_start)) * 1000
                   END AS duration_ms,
                   query
            FROM pg_stat_activity
            WHERE pid <> pg_backend_pid()
              AND backend_type = 'client backend'
              AND state IN ('active', 'idle in transaction', 'idle in transaction (aborted)')
            ORDER BY pid
            """;

    private static final String BLOCKING_SQL = """
            SELECT blocked.pid AS blocked_pid,
                   blocking.pid AS blocking_pid,
                   bl.mode AS blocked_mode,
                   kl.mode AS blocking_mode,
                   bl.locktype AS lock_type,
                   blocked.query AS blocked_query,
                   blocking.query AS blocking_query
            FROM pg_locks bl
            JOIN pg_stat_activity blocked ON blocked.pid = bl.pid
            JOIN pg_locks kl ON kl.locktype = bl.locktype
             AND kl.database IS NOT DISTINCT FROM bl.database
             AND kl.relation IS NOT DISTINCT FROM bl.relation
             AND kl.page IS NOT DISTINCT FROM bl.page
             AND kl.tuple IS NOT DISTINCT FROM bl.tuple
             AND kl.virtualxid IS NOT DISTINCT FROM bl.virtualxid
             AND kl.transactionid IS NOT DISTINCT FROM bl.transactionid
             AND kl.classid IS NOT DISTINCT FROM bl.classid
             AND kl.objid IS NOT DISTINCT FROM bl.objid
             AND kl.objsubid IS NOT DISTINCT FROM bl.objsubid
             AND kl.pid IS DISTINCT FROM bl.pid
             AND kl.granted
            JOIN pg_stat_activity blocking ON blocking.pid = kl.pid
            WHERE NOT bl.granted
              AND blocked.pid <> pg_backend_pid()
            ORDER BY blocked.pid, blocking.pid
            """;

    private static final String TOP_QUERIES_AVAILABILITY_SQL = "SELECT to_regclass('pg_stat_statements') IS NOT NULL";

    private static final String TOP_QUERIES_SQL = """
            SELECT queryid::text AS query_id, query, calls,
                   total_exec_time AS total_exec_time_ms,
                   mean_exec_time AS mean_exec_time_ms,
                   rows AS rows_returned
            FROM pg_stat_statements
            ORDER BY total_exec_time DESC
            LIMIT ?
            """;

    /**
     * Creates the PostgreSQL dialect.
     */
    public PostgresDialect() {
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getJdbcPrefix() {
        return JDBC_PREFIX;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Accepts {@code jdbc:postgresql://host[:port]/db[?params]}, the empty-authority form
     * {@code jdbc:postgresql:///db} and the bare form {@code jdbc:postgresql:db[?params]}; PgJDBC connects to
     * {@code localhost} in the last two cases.</p>
     */
    @Override
    public JdbcUrlInfo parseJdbcUrl(String jdbcUrl) {
        String trimmed = DialectSupport.requireUrl(jdbcUrl, JDBC_PREFIX, NAME);
        return DialectSupport.parseAuthorityForm(NAME, trimmed.substring(JDBC_PREFIX.length()), true,
                FORBIDDEN_JDBC_QUERY_KEYS);
    }

    @Override
    public Set<String> forbiddenJdbcQueryKeys() {
        return FORBIDDEN_JDBC_QUERY_KEYS;
    }

    /**
     * {@inheritDoc}
     *
     * <p>PgJDBC expresses {@code connectTimeout}, {@code socketTimeout} and {@code loginTimeout} in seconds.</p>
     */
    @Override
    public Map<String, String> connectionTimeoutProperties(int connectTimeoutSeconds, int socketTimeoutSeconds) {
        return Map.of(
                "connectTimeout", Integer.toString(connectTimeoutSeconds),
                "loginTimeout", Integer.toString(connectTimeoutSeconds),
                "socketTimeout", Integer.toString(socketTimeoutSeconds));
    }

    @Override
    public String getSchemaLoadSql() {
        return SCHEMA_SQL;
    }

    @Override
    public String getStatsTablesSql() {
        return STATS_TABLES_SQL;
    }

    @Override
    public String getStatsIndexesSql() {
        return STATS_INDEXES_SQL;
    }

    @Override
    public String getActivitySql() {
        return ACTIVITY_SQL;
    }

    @Override
    public String getBlockingSql() {
        return BLOCKING_SQL;
    }

    @Override
    public String getTopQueriesAvailabilitySql() {
        return TOP_QUERIES_AVAILABILITY_SQL;
    }

    @Override
    public String getTopQueriesSql() {
        return TOP_QUERIES_SQL;
    }

    @Override
    public boolean isObjectUnavailable(SQLException error) {
        return DialectSupport.matches(error, UNAVAILABLE_SQL_STATES, Set.of());
    }

    @Override
    public ExplainCommand explainCommand(String validatedSql, boolean analyze) {
        String prefix = analyze ? "EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " : "EXPLAIN (FORMAT JSON) ";
        return ExplainCommand.singleStep(prefix + validatedSql, ExplainFormat.POSTGRES_JSON, analyze);
    }

    @Override
    public boolean supportsExplainAnalyze() {
        return true;
    }

    @Override
    public boolean supportsExplainAnalyzeBuffers() {
        return true;
    }

    @Override
    public LexerRules lexerRules() {
        return LexerRules.POSTGRESQL;
    }

    @Override
    public boolean isDangerousFunction(String functionName) {
        return DANGEROUS_FUNCTIONS.contains(DialectSupport.unqualifiedName(functionName));
    }

    @Override
    public String normalizeSql(String sql) {
        if (sql == null || sql.isBlank()) {
            return "";
        }
        return SqlNormalizer.normalize(sql);
    }

    @Override
    public List<String> parseIndexKeyColumns(String indexDefinition) {
        return DbSchemaAnalyzer.parseIndexDefinition(indexDefinition).keyColumns();
    }

    /**
     * {@inheritDoc}
     *
     * <p>Uses the PostgreSQL {@code pg_get_indexdef} grammar: {@code INCLUDE} columns and expressions are not
     * key columns, and a partial index ({@code WHERE ...}) never supports a foreign key.</p>
     */
    @Override
    public boolean supportsForeignKey(String indexDefinition, List<String> fkColumns) {
        if (indexDefinition == null || indexDefinition.isBlank()) {
            return false;
        }
        DbSchemaAnalyzer.IndexParse parsed = DbSchemaAnalyzer.parseIndexDefinition(indexDefinition);
        return !parsed.partial() && DialectSupport.leadingColumnsCover(parsed.keyColumns(), fkColumns, false);
    }
}
