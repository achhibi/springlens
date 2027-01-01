package dev.springlens.service.dialect;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.service.SqlNormalizer;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Oracle Database 19c+ dialect (thin driver {@code ojdbc11}, {@code jdbc:oracle:thin:@...}).
 *
 * <p>Catalog queries use the {@code ALL_*} views (visible with ordinary grants) rather than {@code DBA_*};
 * activity and blocking use {@code v$session}, {@code v$lock}, {@code v$process} and {@code v$sql}; top queries use
 * {@code v$sqlstats}. Dynamic performance views require {@code SELECT_CATALOG_ROLE} or explicit grants: missing
 * privileges are reported through {@link #isObjectUnavailable(SQLException)}.</p>
 *
 * <p>Plans are obtained in two steps inside the caller's rolled-back transaction:
 * {@code EXPLAIN PLAN SET STATEMENT_ID = '<id>' FOR <sql>} then
 * {@code SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, ?, 'ALL'))}. {@code EXPLAIN PLAN} never
 * executes the query, so actual statistics are not available.</p>
 */
public class OracleDialect implements DatabaseDialect {

    /** Dialect name. */
    public static final String NAME = "oracle";

    /** JDBC prefix. */
    public static final String JDBC_PREFIX = "jdbc:oracle:";

    private static final String THIN = "thin:";

    /**
     * Normalized forbidden query keys (EZConnect Plus parameters and connection properties): credentials,
     * alternative naming configuration and proxy/source routes that would reach another host.
     */
    private static final Set<String> FORBIDDEN_JDBC_QUERY_KEYS = Set.of(
            "password", "oracle.jdbc.password", "tnsadmin", "oracle.net.tnsadmin",
            "httpsproxy", "httpsproxyport", "sourceroute");

    /**
     * Upper-case packages and object types whose members have side effects: sleeping, locks, pipes and alerts,
     * network or file access, job scheduling, dynamic SQL (which would bypass the read-only lexical validation)
     * and session state changes. A qualified call is refused if any segment matches.
     */
    private static final Set<String> DANGEROUS_PACKAGES = Set.of(
            "DBMS_LOCK", "DBMS_SESSION", "DBMS_PIPE", "DBMS_ALERT",
            "DBMS_SQL", "DBMS_SYS_SQL", "DBMS_XMLGEN", "DBMS_XMLQUERY",
            "DBMS_SCHEDULER", "DBMS_JOB", "DBMS_AQ", "DBMS_AQADM",
            "DBMS_LDAP", "DBMS_JAVA", "DBMS_BACKUP_RESTORE", "DBMS_NETWORK_ACL_ADMIN",
            "UTL_HTTP", "UTL_FILE", "UTL_TCP", "UTL_SMTP", "UTL_MAIL", "UTL_INADDR",
            "HTTPURITYPE");

    /** ORA-00942, ORA-01031, ORA-01039, ORA-02030, ORA-04043. */
    private static final Set<Integer> UNAVAILABLE_VENDOR_CODES = Set.of(942, 1031, 1039, 2030, 4043);

    private static final Pattern STATEMENT_ID = Pattern.compile("[A-Z0-9_]{1,30}");

    private static final Pattern DESCRIPTOR_HOST = Pattern.compile("\\(\\s*HOST\\s*=\\s*([^)\\s]+)\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESCRIPTOR_PORT = Pattern.compile("\\(\\s*PORT\\s*=\\s*([^)\\s]+)\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESCRIPTOR_SERVICE =
            Pattern.compile("\\(\\s*(?:SERVICE_NAME|SID)\\s*=\\s*([^)\\s]+)\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESCRIPTOR_FORBIDDEN =
            Pattern.compile("\\(\\s*(?:HTTPS_PROXY|HTTPS_PROXY_PORT|SOURCE_ROUTE)\\s*=", Pattern.CASE_INSENSITIVE);
    /** Descriptor sections that declare or rotate between several addresses. */
    private static final Pattern DESCRIPTOR_MULTI_ADDRESS = Pattern.compile(
            "\\(\\s*(?:ADDRESS_LIST|DESCRIPTION_LIST|FAILOVER|LOAD_BALANCE)\\s*=", Pattern.CASE_INSENSITIVE);

    /** Restricts catalog queries to application schemas. */
    private static final String USER_SCHEMAS = "(SELECT username FROM all_users WHERE oracle_maintained = 'N')";

    private static final String SCHEMA_SQL = """
            SELECT c.owner AS table_schema, c.table_name, c.column_name, c.data_type,
                   c.data_length, c.data_precision, c.data_scale,
                   c.nullable, c.data_default
            FROM all_tab_columns c
            JOIN all_tables t ON t.owner = c.owner AND t.table_name = c.table_name
            WHERE c.owner IN %s
            ORDER BY c.owner, c.table_name, c.column_id
            """.formatted(USER_SCHEMAS);

    private static final String STATS_TABLES_SQL = """
            SELECT s.owner AS table_schema, s.table_name, s.num_rows, s.blocks, s.empty_blocks,
                   s.avg_row_len, s.last_analyzed, s.stale_stats
            FROM all_tab_statistics s
            WHERE s.object_type = 'TABLE'
              AND s.owner IN %s
            ORDER BY s.owner, s.table_name
            """.formatted(USER_SCHEMAS);

    private static final String STATS_INDEXES_SQL = """
            SELECT i.table_owner AS table_schema, i.table_name, i.owner AS index_owner, i.index_name,
                   i.index_type, i.uniqueness, i.status, i.blevel, i.leaf_blocks, i.distinct_keys,
                   i.num_rows, i.last_analyzed
            FROM all_indexes i
            WHERE i.table_owner IN %s
            ORDER BY i.table_owner, i.table_name, i.index_name
            """.formatted(USER_SCHEMAS);

    private static final String ACTIVITY_SQL = """
            SELECT s.sid AS pid, s.serial# AS serial, s.username, s.osuser, s.machine, s.program,
                   s.status, s.state, s.wait_class, s.event,
                   s.last_call_et * 1000 AS duration_ms,
                   s.sql_id, q.sql_text AS query
            FROM v$session s
            LEFT JOIN v$sql q ON q.sql_id = s.sql_id AND q.child_number = s.sql_child_number
            WHERE s.type = 'USER'
              AND s.sid <> TO_NUMBER(SYS_CONTEXT('USERENV', 'SID'))
              AND (s.status = 'ACTIVE' OR s.taddr IS NOT NULL)
            ORDER BY s.sid
            """;

    private static final String BLOCKING_SQL = """
            SELECT w.sid AS blocked_pid,
                   w.blocking_session AS blocking_pid,
                   wl.request AS blocked_mode,
                   bl.lmode AS blocking_mode,
                   wl.type AS lock_type,
                   wq.sql_text AS blocked_query,
                   bq.sql_text AS blocking_query,
                   bp.spid AS blocking_os_pid
            FROM v$session w
            JOIN v$session b ON b.sid = w.blocking_session
            LEFT JOIN v$lock wl ON wl.sid = w.sid AND wl.request > 0
            LEFT JOIN v$lock bl ON bl.sid = b.sid AND bl.block > 0
             AND bl.type = wl.type AND bl.id1 = wl.id1 AND bl.id2 = wl.id2
            LEFT JOIN v$process bp ON bp.addr = b.paddr
            LEFT JOIN v$sqlarea wq ON wq.sql_id = w.sql_id
            LEFT JOIN v$sqlarea bq ON bq.sql_id = NVL(b.sql_id, b.prev_sql_id)
            WHERE w.blocking_session IS NOT NULL
            ORDER BY w.sid, w.blocking_session
            """;

    /** Returns 1 when {@code v$sqlstats} is readable; raises ORA-00942 otherwise. */
    private static final String TOP_QUERIES_AVAILABILITY_SQL =
            "SELECT CASE WHEN COUNT(*) >= 0 THEN 1 ELSE 0 END FROM v$sqlstats WHERE ROWNUM <= 1";

    /** {@code v$sqlstats} times are in microseconds: divide by 1000 to obtain milliseconds. */
    private static final String TOP_QUERIES_SQL = """
            SELECT sql_id AS query_id, sql_text AS query, executions AS calls,
                   elapsed_time / 1000 AS total_exec_time_ms,
                   CASE WHEN executions > 0 THEN elapsed_time / 1000 / executions END AS mean_exec_time_ms,
                   rows_processed AS rows_returned,
                   buffer_gets, disk_reads
            FROM v$sqlstats
            ORDER BY elapsed_time DESC
            FETCH FIRST ? ROWS ONLY
            """;

    private static final String PLAN_FETCH_SQL =
            "SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, ?, 'ALL'))";

    /**
     * Creates the Oracle dialect.
     */
    public OracleDialect() {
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
     * <p>Accepted forms (thin driver only): {@code jdbc:oracle:thin:@host[:port][/service][?params]},
     * {@code jdbc:oracle:thin:@//host[:port]/service}, {@code jdbc:oracle:thin:@tcp[s]://host:port/service},
     * the legacy {@code jdbc:oracle:thin:@host:port:SID} and a TNS descriptor
     * {@code jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=...)(PORT=...))(CONNECT_DATA=...))} with
     * exactly one {@code HOST}. TNS aliases and LDAP naming are refused because the target host cannot be
     * verified; {@code user/password@} credentials are refused.</p>
     */
    @Override
    public JdbcUrlInfo parseJdbcUrl(String jdbcUrl) {
        String trimmed = DialectSupport.requireUrl(jdbcUrl, JDBC_PREFIX, NAME);
        String rest = trimmed.substring(JDBC_PREFIX.length());
        if (!rest.regionMatches(true, 0, THIN, 0, THIN.length())) {
            throw DialectSupport.invalid(DB_URL_LABEL + " must use the Oracle thin driver (jdbc:oracle:thin:@...).");
        }
        rest = rest.substring(THIN.length());
        int at = rest.indexOf('@');
        if (at < 0) {
            throw DialectSupport.invalid(DB_URL_LABEL + " must contain '@' followed by the database address.");
        }
        if (at > 0) {
            throw DialectSupport.invalid(DB_URL_LABEL + " must not contain credentials (user/password@...).");
        }
        String target = rest.substring(1).trim();
        if (target.startsWith("(")) {
            return parseDescriptor(target);
        }
        String lower = target.toLowerCase(Locale.ROOT);
        if (lower.startsWith("ldap:") || lower.startsWith("ldaps:")) {
            throw DialectSupport.invalid(DB_URL_LABEL + " must not use directory (LDAP) naming.");
        }
        if (lower.startsWith("tcp://") || lower.startsWith("tcps://")) {
            target = target.substring(target.indexOf("//"));
        }
        return parseEzConnect(target);
    }

    private JdbcUrlInfo parseEzConnect(String target) {
        boolean slashes = target.startsWith("//");
        String body = slashes ? target.substring(2) : target;
        int question = body.indexOf('?');
        String query = question >= 0 ? body.substring(question + 1) : null;
        if (question >= 0) {
            body = body.substring(0, question);
        }
        int slash = body.indexOf('/');
        String authority = slash >= 0 ? body.substring(0, slash) : body;
        String database = slash >= 0 ? emptyToNull(body.substring(slash + 1)) : null;
        if (!slashes && slash < 0) {
            int colons = colonsOutsideBrackets(authority);
            if (colons == 0) {
                throw DialectSupport.invalid(DB_URL_LABEL
                        + " must not use a TNS alias (the target host cannot be verified); use host:port/service.");
            }
            if (colons == 2) {
                int last = authority.lastIndexOf(':');
                database = emptyToNull(authority.substring(last + 1));
                authority = authority.substring(0, last);
            }
        }
        if (authority.isBlank()) {
            throw DialectSupport.invalid(DB_URL_LABEL + " contains an empty host.");
        }
        DialectSupport.HostPort hostPort = DialectSupport.parseSingleAuthority(authority.trim());
        Map<String, String> params = query == null ? Map.of() : DialectSupport.parseQuery(query, FORBIDDEN_JDBC_QUERY_KEYS);
        return new JdbcUrlInfo(NAME, hostPort.host(), hostPort.port(), database, params);
    }

    private JdbcUrlInfo parseDescriptor(String descriptor) {
        int depth = 0;
        for (int i = 0; i < descriptor.length(); i++) {
            char ch = descriptor.charAt(i);
            if (ch == '(') {
                depth++;
            }
            else if (ch == ')') {
                depth--;
                if (depth < 0) {
                    break;
                }
            }
        }
        if (depth != 0) {
            throw DialectSupport.invalid(DB_URL_LABEL + " contains an unbalanced TNS descriptor.");
        }
        if (DESCRIPTOR_FORBIDDEN.matcher(descriptor).find()) {
            throw new SpringLensException(ErrorCodes.FORBIDDEN_JDBC_PARAM,
                    DB_URL_LABEL + " must not use HTTPS_PROXY or SOURCE_ROUTE in the TNS descriptor.",
                    "Use a single ADDRESS with a local HOST.");
        }
        if (DESCRIPTOR_MULTI_ADDRESS.matcher(descriptor).find()) {
            // Even with a single HOST today, these sections exist to fail over or balance to other addresses.
            throw new SpringLensException(ErrorCodes.INVALID_JDBC_URL,
                    DB_URL_LABEL + " must not use ADDRESS_LIST, DESCRIPTION_LIST, FAILOVER or LOAD_BALANCE.",
                    "Use a single (ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=...)) or host:port/service.");
        }
        Matcher host = DESCRIPTOR_HOST.matcher(descriptor);
        if (!host.find()) {
            throw DialectSupport.invalid(DB_URL_LABEL + " TNS descriptor has no HOST.");
        }
        String hostValue = host.group(1);
        if (host.find()) {
            throw new SpringLensException(ErrorCodes.INVALID_JDBC_URL,
                    "Multiple hosts are not supported in " + DB_URL_LABEL + ".",
                    "Use a single localhost or 127.0.0.1 host.");
        }
        if (hostValue.startsWith("[") && hostValue.endsWith("]")) {
            hostValue = hostValue.substring(1, hostValue.length() - 1);
        }
        Matcher port = DESCRIPTOR_PORT.matcher(descriptor);
        Integer portValue = null;
        if (port.find()) {
            portValue = DialectSupport.parsePort(port.group(1));
            if (port.find()) {
                throw DialectSupport.invalid(DB_URL_LABEL + " TNS descriptor declares several ports.");
            }
        }
        Matcher service = DESCRIPTOR_SERVICE.matcher(descriptor);
        String serviceValue = service.find() ? service.group(1) : null;
        return new JdbcUrlInfo(NAME, hostValue, portValue, serviceValue, Map.of());
    }

    private static int colonsOutsideBrackets(String authority) {
        int count = 0;
        boolean inBracket = false;
        for (int i = 0; i < authority.length(); i++) {
            char ch = authority.charAt(i);
            if (ch == '[') {
                inBracket = true;
            }
            else if (ch == ']') {
                inBracket = false;
            }
            else if (ch == ':' && !inBracket) {
                count++;
            }
        }
        return count;
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    @Override
    public Set<String> forbiddenJdbcQueryKeys() {
        return FORBIDDEN_JDBC_QUERY_KEYS;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The thin driver expresses {@code oracle.net.CONNECT_TIMEOUT} and {@code oracle.jdbc.ReadTimeout} in
     * milliseconds.</p>
     */
    @Override
    public Map<String, String> connectionTimeoutProperties(int connectTimeoutSeconds, int socketTimeoutSeconds) {
        return Map.of(
                "oracle.net.CONNECT_TIMEOUT", Long.toString(connectTimeoutSeconds * 1000L),
                "oracle.jdbc.ReadTimeout", Long.toString(socketTimeoutSeconds * 1000L));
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
        return DialectSupport.matches(error, Set.of(), UNAVAILABLE_VENDOR_CODES);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Generates a fresh random statement identifier; {@code analyze} is ignored because {@code EXPLAIN PLAN}
     * never executes the query ({@link ExplainCommand#analyzeApplied()} is always {@code false}).</p>
     */
    @Override
    public ExplainCommand explainCommand(String validatedSql, boolean analyze) {
        String id = "SL" + UUID.randomUUID().toString().replace("-", "").substring(0, 24).toUpperCase(Locale.ROOT);
        return explainCommand(validatedSql, id);
    }

    /**
     * Builds the two-step explain command with an explicit statement identifier.
     *
     * <p>{@code EXPLAIN PLAN SET STATEMENT_ID} only accepts a literal, so the identifier is restricted to
     * {@code [A-Z0-9_]{1,30}} before being inlined; the plan is then read with a bound parameter.</p>
     *
     * @param validatedSql query accepted by the read-only validator, without trailing semicolon
     * @param statementId plan identifier matching {@code [A-Z0-9_]{1,30}}
     * @return the two-step command
     * @throws IllegalArgumentException if the identifier does not match the allowed pattern
     */
    public ExplainCommand explainCommand(String validatedSql, String statementId) {
        if (statementId == null || !STATEMENT_ID.matcher(statementId).matches()) {
            throw new IllegalArgumentException("Invalid EXPLAIN PLAN statement identifier.");
        }
        String explain = "EXPLAIN PLAN SET STATEMENT_ID = '" + statementId + "' FOR " + validatedSql;
        return new ExplainCommand(explain, PLAN_FETCH_SQL, List.of(statementId), ExplainFormat.ORACLE_XPLAN_TEXT, false);
    }

    @Override
    public boolean supportsExplainAnalyze() {
        return false;
    }

    @Override
    public boolean supportsExplainAnalyzeBuffers() {
        return false;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Always {@code true}: {@code EXPLAIN PLAN} inserts into {@code PLAN_TABLE}, which a server-side
     * {@code SET TRANSACTION READ ONLY} would reject.</p>
     */
    @Override
    public boolean explainWritesPlanTable() {
        return true;
    }

    @Override
    public LexerRules lexerRules() {
        return LexerRules.ORACLE;
    }

    @Override
    public boolean isDangerousFunction(String functionName) {
        for (String segment : DialectSupport.nameSegments(functionName)) {
            if (DANGEROUS_PACKAGES.contains(segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Refuses references into side-effect packages (parameterless package functions are called without
     * parentheses) and {@code sequence.NEXTVAL}, which increments the sequence outside any rollback.</p>
     */
    @Override
    public boolean isDangerousReference(String qualifiedName) {
        List<String> segments = DialectSupport.nameSegments(qualifiedName);
        if (segments.size() < 2) {
            return false;
        }
        return "NEXTVAL".equals(segments.get(segments.size() - 1)) || isDangerousFunction(qualifiedName);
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
     * <p>Understands {@code DBMS_METADATA.GET_DDL} output ({@code CREATE INDEX "O"."I" ON "O"."T" ("A", "B")}).</p>
     */
    @Override
    public List<String> parseIndexKeyColumns(String indexDefinition) {
        return List.copyOf(DialectSupport.parsePlainKeyColumns(indexDefinition));
    }

    /**
     * {@inheritDoc}
     *
     * <p>Names are compared case-insensitively because unquoted Oracle identifiers are folded to upper case.</p>
     */
    @Override
    public boolean supportsForeignKey(String indexDefinition, List<String> fkColumns) {
        return DialectSupport.leadingColumnsCover(parseIndexKeyColumns(indexDefinition), fkColumns, true);
    }
}
