package dev.springlens.service.dialect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.springlens.SpringLensException;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

class DatabaseDialectTest {

    private final PostgresDialect postgres = new PostgresDialect();
    private final MySqlDialect mysql = new MySqlDialect();
    private final MariaDbDialect mariadb = new MariaDbDialect();
    private final OracleDialect oracle = new OracleDialect();
    private final DatabaseDialectResolver resolver = new DatabaseDialectResolver();

    // --- Resolver -------------------------------------------------------------------------------------------

    @Test
    void resolverDetectsDialectFromSchemeAndDefaultsToPostgres() {
        assertThat(resolver.resolve("jdbc:postgresql://localhost/app").getName()).isEqualTo("postgresql");
        assertThat(resolver.resolve("jdbc:mysql://localhost/app").getName()).isEqualTo("mysql");
        assertThat(resolver.resolve("jdbc:mariadb://localhost/app").getName()).isEqualTo("mariadb");
        assertThat(resolver.resolve("jdbc:oracle:thin:@localhost:1521/XE").getName()).isEqualTo("oracle");
        assertThat(resolver.resolve("").getName()).isEqualTo("postgresql");
        assertThat(resolver.resolve((String) null).getName()).isEqualTo("postgresql");
        assertThat(resolver.resolve("jdbc:h2:mem:x").getName()).isEqualTo("postgresql");
        assertThat(resolver.findByJdbcUrl("jdbc:h2:mem:x")).isEmpty();
        assertThat(resolver.resolve("auto", "jdbc:mariadb://localhost/app").getName()).isEqualTo("mariadb");
        assertThat(resolver.resolve(" Oracle ", "").getName()).isEqualTo("oracle");
    }

    // --- Dangerous functions ----------------------------------------------------------------------------------

    @Test
    void postgresDangerousFunctionsDoNotThrowAndHandleQualifiedNames() {
        // Set.of(...) with a duplicate used to throw IllegalArgumentException on every call.
        assertThat(postgres.isDangerousFunction("pg_terminate_backend")).isTrue();
        assertThat(postgres.isDangerousFunction("pg_catalog.pg_sleep")).isTrue();
        assertThat(postgres.isDangerousFunction("\"pg_catalog\".\"PG_SLEEP\"")).isTrue();
        assertThat(postgres.isDangerousFunction("set_config")).isTrue();
        assertThat(postgres.isDangerousFunction("lower")).isFalse();
        assertThat(postgres.isDangerousFunction(null)).isFalse();
    }

    @Test
    void mysqlDangerousFunctionsUseRealFunctionNames() {
        for (String fn : List.of("SLEEP", "benchmark", "LOAD_FILE", "GET_LOCK", "RELEASE_LOCK", "IS_FREE_LOCK",
                "IS_USED_LOCK", "RELEASE_ALL_LOCKS", "mysql.sleep")) {
            assertThat(mysql.isDangerousFunction(fn)).as(fn).isTrue();
        }
        assertThat(mysql.isDangerousFunction("CONCAT")).isFalse();
        assertThat(mysql.isDangerousFunction("NEXTVAL")).isFalse();
        assertThat(mariadb.isDangerousFunction("NEXTVAL")).isTrue();
        assertThat(mariadb.isDangerousFunction("SLEEP")).isTrue();
    }

    @Test
    void oracleBlocksSideEffectPackagesButNotHarmlessBuiltins() {
        for (String fn : List.of("DBMS_LOCK.SLEEP", "dbms_session.sleep", "SYS.UTL_HTTP.REQUEST", "UTL_FILE.FOPEN",
                "UTL_TCP.OPEN_CONNECTION", "UTL_INADDR.GET_HOST_ADDRESS", "DBMS_SQL.EXECUTE",
                "DBMS_PIPE.RECEIVE_MESSAGE", "DBMS_SCHEDULER.CREATE_JOB", "HTTPURITYPE", "\"SYS\".\"DBMS_LOCK\".\"SLEEP\"")) {
            assertThat(oracle.isDangerousFunction(fn)).as(fn).isTrue();
        }
        for (String fn : List.of("SYS_EXTRACT_UTC", "SYS_CONTEXT", "SYS_GUID", "UPPER", "DBMS_XPLAN.DISPLAY")) {
            assertThat(oracle.isDangerousFunction(fn)).as(fn).isFalse();
        }
    }

    // --- JDBC URL parsing -------------------------------------------------------------------------------------

    @Test
    void postgresParsesAllAcceptedForms() {
        JdbcUrlInfo full = postgres.parseJdbcUrl("jdbc:postgresql://localhost:5432/app?ApplicationName=x");
        assertThat(full.host()).isEqualTo("localhost");
        assertThat(full.port()).isEqualTo(5432);
        assertThat(full.database()).isEqualTo("app");
        assertThat(full.parameters()).containsEntry("ApplicationName", "x");
        assertThat(postgres.parseJdbcUrl("jdbc:postgresql:app").implicitLocalhost()).isTrue();
        assertThat(postgres.parseJdbcUrl("jdbc:postgresql:///app").implicitLocalhost()).isTrue();
        assertThat(postgres.parseJdbcUrl("jdbc:postgresql://[::1]:5432/app").host()).isEqualTo("::1");
    }

    @Test
    void postgresEnforcesForbiddenParameters() {
        for (String url : List.of("jdbc:postgresql://localhost/app?pghost=x", "jdbc:postgresql://localhost/app?password=x",
                "jdbc:postgresql://localhost/app?socketFactory=x", "jdbc:postgresql://localhost/app?target_server_type=any",
                "jdbc:postgresql://localhost/app?%68ost=x")) {
            assertCode("FORBIDDEN_JDBC_PARAM", () -> postgres.parseJdbcUrl(url));
        }
        assertCode("INVALID_JDBC_URL", () -> postgres.parseJdbcUrl("jdbc:postgresql://u:p@localhost/app"));
        assertThat(postgres.validateJdbcUrl("jdbc:postgresql://localhost/app")).isTrue();
        assertThat(postgres.validateJdbcUrl("jdbc:mysql://localhost/app")).isFalse();
    }

    @Test
    void mysqlAcceptsOnlySingleHostUrls() {
        JdbcUrlInfo info = mysql.parseJdbcUrl("jdbc:mysql://127.0.0.1:3306/shop?useSSL=false");
        assertThat(info.host()).isEqualTo("127.0.0.1");
        assertThat(info.port()).isEqualTo(3306);
        assertThat(info.database()).isEqualTo("shop");
        assertCode("INVALID_JDBC_URL", () -> mysql.parseJdbcUrl("jdbc:mysql://localhost:3306,localhost:3307/app"));
        assertCode("INVALID_JDBC_URL", () -> mysql.parseJdbcUrl("jdbc:mysql://root:pw@localhost/app"));
        assertCode("INVALID_JDBC_URL", () -> mysql.parseJdbcUrl("jdbc:mysql://address=(host=evil)(port=3306)/app"));
        assertCode("INVALID_JDBC_URL", () -> mysql.parseJdbcUrl("jdbc:mysql:loadbalance://localhost/app"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> mysql.parseJdbcUrl("jdbc:mysql://localhost/app?allowLoadLocalInfile=true"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> mysql.parseJdbcUrl("jdbc:mysql://localhost/app?autoDeserialize=true"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> mariadb.parseJdbcUrl("jdbc:mariadb://localhost/app?allowLocalInfile=true"));
        assertCode("INVALID_JDBC_URL", () -> mariadb.parseJdbcUrl("jdbc:mysql://localhost/app"));
    }

    @Test
    void oracleParsesThinUrlFormsAndRefusesUnverifiableTargets() {
        JdbcUrlInfo ez = oracle.parseJdbcUrl("jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
        assertThat(ez.host()).isEqualTo("localhost");
        assertThat(ez.port()).isEqualTo(1521);
        assertThat(ez.database()).isEqualTo("FREEPDB1");
        JdbcUrlInfo sid = oracle.parseJdbcUrl("jdbc:oracle:thin:@127.0.0.1:1521:XE");
        assertThat(sid.host()).isEqualTo("127.0.0.1");
        assertThat(sid.database()).isEqualTo("XE");
        assertThat(oracle.parseJdbcUrl("jdbc:oracle:thin:@localhost:1521/XE").database()).isEqualTo("XE");
        assertThat(oracle.parseJdbcUrl("jdbc:oracle:thin:@tcps://localhost:2484/XE").port()).isEqualTo(2484);
        JdbcUrlInfo tns = oracle.parseJdbcUrl(
                "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=1521))(CONNECT_DATA=(SERVICE_NAME=XE)))");
        assertThat(tns.host()).isEqualTo("localhost");
        assertThat(tns.port()).isEqualTo(1521);
        assertThat(tns.database()).isEqualTo("XE");

        assertCode("INVALID_JDBC_URL", () -> oracle.parseJdbcUrl("jdbc:oracle:thin:@MYALIAS"));
        assertCode("INVALID_JDBC_URL", () -> oracle.parseJdbcUrl("jdbc:oracle:thin:scott/tiger@localhost:1521/XE"));
        assertCode("INVALID_JDBC_URL", () -> oracle.parseJdbcUrl("jdbc:oracle:oci:@localhost:1521/XE"));
        assertCode("INVALID_JDBC_URL", () -> oracle.parseJdbcUrl("jdbc:oracle:thin:@ldap://ldap.example.com/XE"));
        assertCode("INVALID_JDBC_URL", () -> oracle.parseJdbcUrl(
                "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS_LIST=(ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=1521))"
                        + "(ADDRESS=(PROTOCOL=TCP)(HOST=evil)(PORT=1521)))(CONNECT_DATA=(SERVICE_NAME=XE)))"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> oracle.parseJdbcUrl(
                "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(HTTPS_PROXY=evil)(PROTOCOL=TCPS)(HOST=localhost)(PORT=2484)))"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> oracle.parseJdbcUrl("jdbc:oracle:thin:@//localhost:1521/XE?TNS_ADMIN=/tmp"));
    }

    // --- Index / foreign key analysis -------------------------------------------------------------------------

    @Test
    void mysqlIndexParsingNoLongerThrowsAndChecksLeadingColumns() {
        // The former fallback used split("(") which throws PatternSyntaxException.
        assertThat(mysql.parseIndexKeyColumns("KEY `idx_order_customer` (`customer_id`,`created_at`)"))
                .containsExactly("customer_id", "created_at");
        assertThat(mysql.parseIndexKeyColumns("CREATE INDEX idx ON orders (a, b DESC)")).containsExactly("a", "b");
        assertThat(mysql.parseIndexKeyColumns("KEY `p` (`name`(10),`x`)")).isEmpty();
        assertThat(mysql.parseIndexKeyColumns("KEY `f` ((lower(`email`)),`x`)")).isEmpty();
        assertThat(mysql.parseIndexKeyColumns("garbage")).isEmpty();

        assertThat(mysql.supportsForeignKey("KEY `i` (`a`,`b`,`c`)", List.of("B", "a"))).isTrue();
        // Containing the column somewhere is not enough: it must be a leading key column.
        assertThat(mysql.supportsForeignKey("KEY `i` (`x`,`customer_id`)", List.of("customer_id"))).isFalse();
        assertThat(mysql.supportsForeignKey("KEY `i` (`customer_id_old`)", List.of("customer_id"))).isFalse();
    }

    @Test
    void oracleForeignKeySupportUsesLeadingColumns() {
        String ddl = "CREATE INDEX \"APP\".\"I\" ON \"APP\".\"ORDERS\" (\"CUSTOMER_ID\", \"STATUS\")";
        assertThat(oracle.parseIndexKeyColumns(ddl)).containsExactly("CUSTOMER_ID", "STATUS");
        assertThat(oracle.supportsForeignKey(ddl, List.of("customer_id"))).isTrue();
        assertThat(oracle.supportsForeignKey(ddl, List.of("STATUS"))).isFalse();
        assertThat(oracle.supportsForeignKey(ddl, List.of("CUSTOMER_ID", "STATUS", "X"))).isFalse();
    }

    @Test
    void postgresForeignKeySupportMatchesProjectRules() {
        assertThat(postgres.supportsForeignKey("CREATE INDEX i ON public.t USING btree (b, a, c)", List.of("a", "b"))).isTrue();
        assertThat(postgres.supportsForeignKey("CREATE INDEX i ON public.t USING btree (a) WHERE (a > 0)", List.of("a"))).isFalse();
        assertThat(postgres.supportsForeignKey("CREATE INDEX i ON public.t USING btree (a, b)", List.of("b"))).isFalse();
    }

    // --- Catalog SQL ------------------------------------------------------------------------------------------

    @Test
    void catalogSqlUsesExistingViewsAndColumns() {
        assertThat(postgres.getBlockingSql()).doesNotContain("DISTINCT From").doesNotContain("DISTINCT from");
        assertThat(mysql.getBlockingSql()).contains("performance_schema.data_lock_waits")
                .contains("performance_schema.data_locks").contains("information_schema.innodb_trx")
                .doesNotContain("innodb_locks");
        assertThat(mysql.getActivitySql()).contains("p.info").doesNotContain(" sql,").doesNotContain("progress");
        assertThat(mysql.getSchemaLoadSql()).contains("'mysql'");
        assertThat(mysql.getTopQueriesSql()).contains("LIMIT ?");
        assertThat(mariadb.getBlockingSql()).contains("innodb_lock_waits");
        assertThat(oracle.getSchemaLoadSql()).containsIgnoringCase("FROM all_tab_columns").contains("data_default")
                .doesNotContain("column_default");
        assertThat(oracle.getStatsTablesSql()).containsIgnoringCase("all_tab_statistics").doesNotContain("dba_");
        assertThat(oracle.getStatsIndexesSql()).containsIgnoringCase("all_indexes").doesNotContain("dba_");
        assertThat(oracle.getActivitySql()).contains("v$session").contains("v$sql")
                .doesNotContain("v$active_session_history");
        assertThat(oracle.getBlockingSql()).contains("blocking_session").contains("wl.sid").contains("lmode")
                .contains("request").contains("block").contains("paddr");
        assertThat(oracle.getTopQueriesSql()).contains("v$sqlstats").contains("FETCH FIRST ? ROWS ONLY");
    }

    @Test
    void recognisesMissingViewsAndPrivileges() {
        assertThat(postgres.isObjectUnavailable(new SQLException("relation does not exist", "42P01"))).isTrue();
        assertThat(postgres.isObjectUnavailable(new SQLException("must be loaded via shared_preload_libraries", "55000"))).isTrue();
        assertThat(postgres.isObjectUnavailable(new SQLException("syntax error", "42601"))).isFalse();
        assertThat(mysql.isObjectUnavailable(new SQLException("denied", "42000", 1142))).isTrue();
        assertThat(mysql.isObjectUnavailable(new SQLException("no table", "42S02", 1146))).isTrue();
        assertThat(oracle.isObjectUnavailable(new SQLException("ORA-00942", "42000", 942))).isTrue();
        assertThat(oracle.isObjectUnavailable(new SQLException("ORA-01031", "42000", 1031))).isTrue();
        assertThat(oracle.isObjectUnavailable(new SQLException("ORA-00904", "42000", 904))).isFalse();
        assertThat(oracle.isObjectUnavailable(null)).isFalse();
    }

    // --- Explain ----------------------------------------------------------------------------------------------

    @Test
    void explainCommandsFollowEachDialectStrategy() {
        assertThat(postgres.explainCommand("SELECT 1", false).explainSql()).isEqualTo("EXPLAIN (FORMAT JSON) SELECT 1");
        assertThat(postgres.explainCommand("SELECT 1", true).explainSql())
                .isEqualTo("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) SELECT 1");

        assertThat(mysql.explainCommand("SELECT 1", false).format()).isEqualTo(ExplainFormat.MYSQL_JSON);
        ExplainCommand mysqlAnalyze = mysql.explainCommand("SELECT 1", true);
        assertThat(mysqlAnalyze.explainSql()).isEqualTo("EXPLAIN ANALYZE SELECT 1");
        assertThat(mysqlAnalyze.format()).isEqualTo(ExplainFormat.MYSQL_TREE);

        assertThat(mariadb.explainCommand("SELECT 1", true).explainSql()).isEqualTo("ANALYZE FORMAT=JSON SELECT 1");
        assertThat(mariadb.explainCommand("SELECT 1", false).explainSql()).isEqualTo("EXPLAIN FORMAT=JSON SELECT 1");

        ExplainCommand ora = oracle.explainCommand("SELECT 1 FROM dual", "SL_TEST");
        assertThat(ora.isTwoStep()).isTrue();
        assertThat(ora.explainSql()).isEqualTo("EXPLAIN PLAN SET STATEMENT_ID = 'SL_TEST' FOR SELECT 1 FROM dual");
        assertThat(ora.fetchSql()).isEqualTo("SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY(NULL, ?, 'ALL'))");
        assertThat(ora.fetchParameters()).containsExactly("SL_TEST");
        assertThat(ora.analyzeApplied()).isFalse();
        assertThat(oracle.explainCommand("SELECT 1 FROM dual", true).analyzeApplied()).isFalse();
        assertThat(oracle.explainWritesPlanTable()).isTrue();
        assertThat(catchThrowableOfType(() -> oracle.explainCommand("SELECT 1", "x' FOR DROP"),
                IllegalArgumentException.class)).isNotNull();
    }

    @Test
    void connectionTimeoutsUseEachDriverUnit() {
        assertThat(postgres.connectionTimeoutProperties(3, 30)).containsEntry("connectTimeout", "3")
                .containsEntry("socketTimeout", "30");
        assertThat(mysql.connectionTimeoutProperties(3, 30)).containsEntry("connectTimeout", "3000")
                .containsEntry("socketTimeout", "30000");
        assertThat(oracle.connectionTimeoutProperties(3, 30)).containsEntry("oracle.net.CONNECT_TIMEOUT", "3000")
                .containsEntry("oracle.jdbc.ReadTimeout", "30000");
    }

    @Test
    void lexerRulesFlagMysqlExecutableComments() {
        assertThat(mysql.lexerRules().executableComments()).isTrue();
        assertThat(mariadb.lexerRules().hashLineComments()).isTrue();
        assertThat(postgres.lexerRules().dollarQuotedStrings()).isTrue();
        assertThat(oracle.lexerRules().alternativeQuoting()).isTrue();
    }

    private static void assertCode(String expectedCode, Runnable action) {
        SpringLensException ex = catchThrowableOfType(action::run, SpringLensException.class);
        assertThat(ex).as("expected %s", expectedCode).isNotNull();
        assertThat(ex.getCode()).isEqualTo(expectedCode);
    }
}
