package dev.springlens.service.dialect;

import java.util.HashSet;
import java.util.Set;

/**
 * MariaDB 10.6+ dialect (MariaDB Connector/J, {@code jdbc:mariadb://}).
 *
 * <p>Shares the MySQL catalog, lexical rules and index grammar, but differs on plans
 * ({@code EXPLAIN FORMAT=JSON} and {@code ANALYZE FORMAT=JSON}, both JSON), on lock waits (MariaDB keeps
 * {@code information_schema.innodb_lock_waits}/{@code innodb_locks} and has no {@code data_lock_waits}), on the
 * process list ({@code time_ms}) and on sequences ({@code NEXTVAL}/{@code SETVAL} mutate state).</p>
 */
public class MariaDbDialect extends MySqlDialect {

    /** Dialect name. */
    public static final String NAME = "mariadb";

    /** JDBC prefix. */
    public static final String JDBC_PREFIX = "jdbc:mariadb:";

    /**
     * Normalized forbidden query keys: every MySQL forbidden key (the MariaDB driver historically accepts several
     * Connector/J aliases), plus MariaDB local file loading, connection-time SQL and driver extension points
     * ({@code socketFactory}, {@code tlsSocketFactory}, {@code credentialType} plugins).
     */
    private static final Set<String> FORBIDDEN_JDBC_QUERY_KEYS = union(MySqlDialect.FORBIDDEN_JDBC_QUERY_KEYS,
            Set.of("allowlocalinfile", "tlssocketfactory", "credentialtype", "initsql"));

    /** Upper-case names of MariaDB side-effect functions (MySQL ones plus sequence mutation). */
    private static final Set<String> DANGEROUS_FUNCTIONS = Set.of(
            "SLEEP", "BENCHMARK", "LOAD_FILE",
            "GET_LOCK", "RELEASE_LOCK", "RELEASE_ALL_LOCKS", "IS_FREE_LOCK", "IS_USED_LOCK",
            "MASTER_POS_WAIT", "MASTER_GTID_WAIT",
            "NEXTVAL", "SETVAL", "LASTVAL",
            "SYS_EXEC", "SYS_EVAL");

    private static final String ACTIVITY_SQL = """
            SELECT p.id AS pid, p.db, p.user, p.host, p.command, p.state,
                   p.time_ms AS duration_ms, t.trx_started,
                   p.info AS query
            FROM information_schema.processlist p
            LEFT JOIN information_schema.innodb_trx t ON t.trx_mysql_thread_id = p.id
            WHERE p.id <> CONNECTION_ID()
              AND p.command NOT IN ('Daemon', 'Binlog Dump', 'Slave_IO', 'Slave_SQL', 'Slave_worker')
              AND (p.command <> 'Sleep' OR t.trx_id IS NOT NULL)
            ORDER BY p.id
            """;

    private static final String BLOCKING_SQL = """
            SELECT r.trx_mysql_thread_id AS blocked_pid,
                   b.trx_mysql_thread_id AS blocking_pid,
                   rl.lock_mode AS blocked_mode,
                   bl.lock_mode AS blocking_mode,
                   rl.lock_type AS lock_type,
                   rl.lock_table AS object_name, rl.lock_index AS index_name,
                   r.trx_query AS blocked_query,
                   b.trx_query AS blocking_query
            FROM information_schema.innodb_lock_waits w
            JOIN information_schema.innodb_trx r ON r.trx_id = w.requesting_trx_id
            JOIN information_schema.innodb_trx b ON b.trx_id = w.blocking_trx_id
            JOIN information_schema.innodb_locks rl ON rl.lock_id = w.requested_lock_id
            JOIN information_schema.innodb_locks bl ON bl.lock_id = w.blocking_lock_id
            ORDER BY blocked_pid, blocking_pid
            """;

    /**
     * Creates the MariaDB dialect.
     */
    public MariaDbDialect() {
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getJdbcPrefix() {
        return JDBC_PREFIX;
    }

    @Override
    public Set<String> forbiddenJdbcQueryKeys() {
        return FORBIDDEN_JDBC_QUERY_KEYS;
    }

    @Override
    public String getActivitySql() {
        return ACTIVITY_SQL;
    }

    @Override
    public String getBlockingSql() {
        return BLOCKING_SQL;
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@code analyze=true} uses {@code ANALYZE FORMAT=JSON}, which executes the query and adds {@code r_*}
     * actual statistics to the JSON plan.</p>
     */
    @Override
    public ExplainCommand explainCommand(String validatedSql, boolean analyze) {
        String prefix = analyze ? "ANALYZE FORMAT=JSON " : "EXPLAIN FORMAT=JSON ";
        return ExplainCommand.singleStep(prefix + validatedSql, ExplainFormat.MARIADB_JSON, analyze);
    }

    @Override
    public boolean isDangerousFunction(String functionName) {
        return DANGEROUS_FUNCTIONS.contains(DialectSupport.unqualifiedName(functionName));
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        Set<String> all = new HashSet<>(first);
        all.addAll(second);
        return Set.copyOf(all);
    }
}
