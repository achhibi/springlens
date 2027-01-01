package dev.springlens.service.dialect;

import dev.springlens.service.SqlNormalizer;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MySQL 8.0+ dialect (MySQL Connector/J, {@code jdbc:mysql://}).
 *
 * <p>Plans come from {@code EXPLAIN FORMAT=JSON} (estimates) or {@code EXPLAIN ANALYZE} (TREE text with actual
 * statistics, MySQL 8.0.18+). Lock waits come from {@code performance_schema.data_lock_waits} /
 * {@code data_locks} joined with {@code information_schema.innodb_trx} (the former
 * {@code information_schema.innodb_locks} view was removed in MySQL 8.0). Top queries come from
 * {@code performance_schema.events_statements_summary_by_digest}.</p>
 *
 * <p>{@link MariaDbDialect} extends this class and overrides what differs.</p>
 */
public class MySqlDialect implements DatabaseDialect {

    /** Dialect name. */
    public static final String NAME = "mysql";

    /** JDBC prefix. */
    public static final String JDBC_PREFIX = "jdbc:mysql:";

    /**
     * Normalized forbidden query keys: credentials, local file loading, Java deserialization and driver
     * extension points (interceptors, socket factories, property transforms) that are known JDBC attack vectors.
     */
    static final Set<String> FORBIDDEN_JDBC_QUERY_KEYS = Set.of(
            "host", "password", "password1", "password2", "password3",
            "allowloadlocalinfile", "allowloadlocalinfileinpath", "allowurlinlocalinfile",
            "autodeserialize", "queryinterceptors", "statementinterceptors", "exceptioninterceptors",
            "connectionlifecycleinterceptors", "socketfactory", "propertiestransform",
            "loadbalancestrategy", "haloadbalancestrategy", "serverconfigcachefactory",
            // Multi-statement execution would defeat the single-statement rule of the read-only validator;
            // custom collation detection runs extra server-driven queries and deserializes their results.
            "allowmultiqueries", "detectcustomcollations");

    /** Upper-case names of MySQL side-effect functions. */
    private static final Set<String> DANGEROUS_FUNCTIONS = Set.of(
            "SLEEP", "BENCHMARK", "LOAD_FILE",
            "GET_LOCK", "RELEASE_LOCK", "RELEASE_ALL_LOCKS", "IS_FREE_LOCK", "IS_USED_LOCK",
            "MASTER_POS_WAIT", "SOURCE_POS_WAIT", "WAIT_FOR_EXECUTED_GTID_SET", "WAIT_UNTIL_SQL_THREAD_AFTER_GTIDS",
            "SYS_EXEC", "SYS_EVAL");

    /** SQLState for "base table or view not found" and for access violations. */
    private static final Set<String> UNAVAILABLE_SQL_STATES = Set.of("42S02");

    /**
     * ER_DBACCESS_DENIED_ERROR, ER_BAD_DB_ERROR, ER_UNKNOWN_TABLE, ER_TABLEACCESS_DENIED_ERROR,
     * ER_COLUMNACCESS_DENIED_ERROR, ER_NO_SUCH_TABLE, ER_SPECIFIC_ACCESS_DENIED_ERROR.
     */
    private static final Set<Integer> UNAVAILABLE_VENDOR_CODES = Set.of(1044, 1049, 1109, 1142, 1143, 1146, 1227);

    /** System schemas excluded from every catalog query. */
    static final String SYSTEM_SCHEMAS = "'mysql', 'information_schema', 'performance_schema', 'sys'";

    private static final String SCHEMA_SQL = """
            SELECT c.table_schema, c.table_name, c.column_name, c.data_type, c.column_type,
                   c.character_maximum_length, c.numeric_precision, c.numeric_scale,
                   c.is_nullable, c.column_default
            FROM information_schema.columns c
            JOIN information_schema.tables t
              ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE t.table_type = 'BASE TABLE'
              AND c.table_schema NOT IN (%s)
            ORDER BY c.table_schema, c.table_name, c.ordinal_position
            """.formatted(SYSTEM_SCHEMAS);

    private static final String STATS_TABLES_SQL = """
            SELECT t.table_schema, t.table_name, t.table_rows, t.avg_row_length,
                   t.data_length AS table_bytes, t.index_length AS index_bytes,
                   t.data_length + t.index_length AS total_bytes,
                   t.update_time, t.check_time
            FROM information_schema.tables t
            WHERE t.table_type = 'BASE TABLE'
              AND t.table_schema NOT IN (%s)
            ORDER BY t.table_schema, t.table_name
            """.formatted(SYSTEM_SCHEMAS);

    private static final String STATS_INDEXES_SQL = """
            SELECT s.table_schema, s.table_name, s.index_name, s.non_unique, s.seq_in_index, s.column_name,
                   s.sub_part, s.expression, s.cardinality, s.index_type,
                   u.count_read AS idx_scan
            FROM information_schema.statistics s
            LEFT JOIN performance_schema.table_io_waits_summary_by_index_usage u
              ON u.object_schema = s.table_schema AND u.object_name = s.table_name AND u.index_name = s.index_name
            WHERE s.table_schema NOT IN (%s)
            ORDER BY s.table_schema, s.table_name, s.index_name, s.seq_in_index
            """.formatted(SYSTEM_SCHEMAS);

    private static final String ACTIVITY_SQL = """
            SELECT p.id AS pid, p.db, p.user, p.host, p.command, p.state,
                   p.time * 1000 AS duration_ms, t.trx_started,
                   p.info AS query
            FROM information_schema.processlist p
            LEFT JOIN information_schema.innodb_trx t ON t.trx_mysql_thread_id = p.id
            WHERE p.id <> CONNECTION_ID()
              AND p.command NOT IN ('Daemon', 'Binlog Dump', 'Binlog Dump GTID')
              AND (p.command <> 'Sleep' OR t.trx_id IS NOT NULL)
            ORDER BY p.id
            """;

    private static final String BLOCKING_SQL = """
            SELECT r.trx_mysql_thread_id AS blocked_pid,
                   b.trx_mysql_thread_id AS blocking_pid,
                   rl.lock_mode AS blocked_mode,
                   bl.lock_mode AS blocking_mode,
                   rl.lock_type AS lock_type,
                   rl.object_schema, rl.object_name, rl.index_name,
                   r.trx_query AS blocked_query,
                   b.trx_query AS blocking_query
            FROM performance_schema.data_lock_waits w
            JOIN performance_schema.data_locks rl
              ON rl.engine = w.engine AND rl.engine_lock_id = w.requesting_engine_lock_id
            JOIN performance_schema.data_locks bl
              ON bl.engine = w.engine AND bl.engine_lock_id = w.blocking_engine_lock_id
            JOIN information_schema.innodb_trx r ON r.trx_id = w.requesting_engine_transaction_id
            JOIN information_schema.innodb_trx b ON b.trx_id = w.blocking_engine_transaction_id
            ORDER BY blocked_pid, blocking_pid
            """;

    private static final String TOP_QUERIES_AVAILABILITY_SQL = """
            SELECT EXISTS (SELECT 1 FROM performance_schema.setup_consumers
                           WHERE name = 'statements_digest' AND enabled = 'YES')
            """;

    /** {@code performance_schema} timers are in picoseconds: divide by 10^9 to obtain milliseconds. */
    private static final String TOP_QUERIES_SQL = """
            SELECT d.digest AS query_id, d.digest_text AS query, d.count_star AS calls,
                   d.sum_timer_wait / 1000000000 AS total_exec_time_ms,
                   d.avg_timer_wait / 1000000000 AS mean_exec_time_ms,
                   d.sum_rows_sent AS rows_returned,
                   d.sum_rows_examined AS rows_examined,
                   d.schema_name
            FROM performance_schema.events_statements_summary_by_digest d
            WHERE d.digest_text IS NOT NULL
              AND (d.schema_name IS NULL OR d.schema_name NOT IN (%s))
            ORDER BY d.sum_timer_wait DESC
            LIMIT ?
            """.formatted(SYSTEM_SCHEMAS);

    /**
     * Creates the MySQL dialect.
     */
    public MySqlDialect() {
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
     * <p>Only {@code jdbc:mysql://host[:port]/db[?params]} is accepted: the {@code loadbalance:},
     * {@code replication:}, {@code mysql+srv:} and X DevAPI sub-protocols, and the {@code address=(...)} host
     * syntax, can designate several or DNS-discovered hosts.</p>
     */
    @Override
    public JdbcUrlInfo parseJdbcUrl(String jdbcUrl) {
        String trimmed = DialectSupport.requireUrl(jdbcUrl, getJdbcPrefix(), getName());
        return DialectSupport.parseAuthorityForm(getName(), trimmed.substring(getJdbcPrefix().length()), false,
                forbiddenJdbcQueryKeys());
    }

    @Override
    public Set<String> forbiddenJdbcQueryKeys() {
        return FORBIDDEN_JDBC_QUERY_KEYS;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Connector/J expresses {@code connectTimeout} and {@code socketTimeout} in milliseconds.</p>
     */
    @Override
    public Map<String, String> connectionTimeoutProperties(int connectTimeoutSeconds, int socketTimeoutSeconds) {
        return Map.of(
                "connectTimeout", Long.toString(connectTimeoutSeconds * 1000L),
                "socketTimeout", Long.toString(socketTimeoutSeconds * 1000L));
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
        return DialectSupport.matches(error, UNAVAILABLE_SQL_STATES, UNAVAILABLE_VENDOR_CODES);
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@code analyze=true} uses {@code EXPLAIN ANALYZE}, which executes the query and returns a TREE text
     * plan ({@link ExplainFormat#MYSQL_TREE}); otherwise {@code EXPLAIN FORMAT=JSON} returns estimates.</p>
     */
    @Override
    public ExplainCommand explainCommand(String validatedSql, boolean analyze) {
        if (analyze) {
            return ExplainCommand.singleStep("EXPLAIN ANALYZE " + validatedSql, ExplainFormat.MYSQL_TREE, true);
        }
        return ExplainCommand.singleStep("EXPLAIN FORMAT=JSON " + validatedSql, ExplainFormat.MYSQL_JSON, false);
    }

    @Override
    public boolean supportsExplainAnalyze() {
        return true;
    }

    @Override
    public boolean supportsExplainAnalyzeBuffers() {
        return false;
    }

    @Override
    public LexerRules lexerRules() {
        return LexerRules.MYSQL;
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

    /**
     * {@inheritDoc}
     *
     * <p>Understands {@code SHOW CREATE TABLE} key clauses and {@code CREATE INDEX} statements; a column prefix
     * ({@code b(10)}) or a functional key part stops the leading column list.</p>
     */
    @Override
    public List<String> parseIndexKeyColumns(String indexDefinition) {
        return List.copyOf(DialectSupport.parsePlainKeyColumns(indexDefinition));
    }

    /**
     * {@inheritDoc}
     *
     * <p>Column names are compared case-insensitively, as MySQL does.</p>
     */
    @Override
    public boolean supportsForeignKey(String indexDefinition, List<String> fkColumns) {
        return DialectSupport.leadingColumnsCover(parseIndexKeyColumns(indexDefinition), fkColumns, true);
    }
}
