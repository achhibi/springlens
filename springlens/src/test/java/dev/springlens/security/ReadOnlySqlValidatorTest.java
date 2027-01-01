package dev.springlens.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.springlens.SpringLensException;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.MariaDbDialect;
import dev.springlens.service.dialect.MySqlDialect;
import dev.springlens.service.dialect.OracleDialect;

class ReadOnlySqlValidatorTest {

    @Test
    void acceptsSelectAndWithSelect() {
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT * FROM orders"))
                .isEqualTo("SELECT * FROM orders");
        assertThat(ReadOnlySqlValidator.validateAndClean("select id, status from orders where id = 1"))
                .isEqualTo("select id, status from orders where id = 1");
        assertThat(ReadOnlySqlValidator.validateAndClean("WITH recent AS (SELECT id FROM orders) SELECT * FROM recent"))
                .isEqualTo("WITH recent AS (SELECT id FROM orders) SELECT * FROM recent");
        assertThat(ReadOnlySqlValidator.validateAndClean(
                "with a as (select 1), b as (select 2) select * from a cross join b"))
                .startsWith("with a as");
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1 UNION ALL SELECT 2")).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT count(*) FROM t WHERE x IN (SELECT y FROM u)"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT * FROM t FOR JSON PATH")).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("select substring(name from 1 for 2) from t")).isNotBlank();
    }

    @Test
    void toleratesOneOptionalTrailingSemicolonAndRemovesIt() {
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1;")).isEqualTo("SELECT 1");
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1 ;  ")).isEqualTo("SELECT 1");
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1; -- trailing comment")).isEqualTo("SELECT 1");
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT ';' AS semi")).isEqualTo("SELECT ';' AS semi");
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT $$; DROP TABLE users;$$ AS x")).isNotBlank();
    }

    @Test
    void ignoresDestructiveWordsInsideLiteralsCommentsAndQuotedIdentifiers() {
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 'delete from users; drop table x' AS text"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT E'it\\'s; update t set x=1' AS text"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT $tag$ insert into t values (1); grant all $tag$"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1 /* ; delete from users; */")).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1 -- ; truncate users;\n")).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1 AS \"update\", t.\"delete\" FROM t"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT update_reason FROM audit_log"))
                .isNotBlank();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO t VALUES (1)",
            "UPDATE t SET x = 1",
            "DELETE FROM t",
            "DROP TABLE t",
            "ALTER TABLE t ADD COLUMN c int",
            "TRUNCATE t",
            "GRANT ALL ON t TO public",
            "CALL my_procedure()",
            "CREATE TABLE t (id int)",
            "MERGE INTO t USING s ON t.id = s.id WHEN MATCHED THEN UPDATE SET x = 1",
            "COPY t FROM '/tmp/x'",
            "VACUUM t",
            "SET search_path TO public",
            "BEGIN",
            "COMMIT",
            "EXPLAIN SELECT 1",
            "VALUES (1)",
            "(SELECT 1)",
            "\"SELECT\" 1"
    })
    void rejectsAnythingThatDoesNotStartWithSelectOrWith(String sql) {
        assertCode("ONLY_SELECT_ALLOWED", sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "select * from t; drop table t",
            "select 1; select 2",
            "select 1;;",
            "select 1; delete from t;",
            "with x as (select 1) select * from x; truncate t"
    })
    void rejectsMultipleStatements(String sql) {
        assertCode("MULTI_STATEMENT_NOT_ALLOWED", sql);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "with x as (delete from t returning *) select * from x",
            "with x as (update t set a = 1 returning *) select * from x",
            "with x as (select 1) insert into t select * from x",
            "with x as (select 1) update t set a = 1",
            "with x as (select 1) delete from t",
            "select * into new_table from old_table"
    })
    void rejectsDestructiveCteSelectIntoAndRowLocking(String sql) {
        assertCode("FORBIDDEN_SQL_KEYWORD", sql);
    }

    @Test
    void rejectsForUpdateWithSpecificCodeWhenNoOtherForbiddenKeyword() {
        assertCode("FORBIDDEN_LOCKING_CLAUSE", "select * from t for update");
        assertCode("FORBIDDEN_LOCKING_CLAUSE", "select * from t for share");
        assertCode("FORBIDDEN_LOCKING_CLAUSE", "select * from t for no key update");
        assertCode("FORBIDDEN_LOCKING_CLAUSE", "select * from t for key share");
    }

    @Test
    void rejectsWithThatDoesNotEndInATopLevelSelect() {
        assertCode("ONLY_SELECT_ALLOWED", "with x as (select 1) values (1)");
        assertCode("ONLY_SELECT_ALLOWED", "with x as (select 1) table x");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "select nextval('orders_seq')",
            "select setval('orders_seq', 5)",
            "select pg_terminate_backend(123)",
            "select pg_cancel_backend(123)",
            "select pg_reload_conf()",
            "select lo_import('/etc/passwd')",
            "select dblink('host=evil', 'select 1')",
            "select pg_read_file('/etc/passwd')",
            "select \"nextval\"('orders_seq')",
            "select pg_advisory_lock(1)",
            "select pg_advisory_xact_lock(1)",
            "select pg_advisory_lock_shared(1)",
            "select pg_advisory_xact_lock_shared(1)",
            "select pg_try_advisory_lock(1)",
            "select pg_try_advisory_xact_lock(1)",
            "select pg_try_advisory_lock_shared(1)",
            "select pg_try_advisory_xact_lock_shared(1)",
            "select pg_sleep(1)",
            "select pg_sleep_for('1s')",
            "select pg_sleep_until(now())",
            "select set_config('work_mem', '1GB', false)",
            "select \"pg_sleep\"(1)",
            "select pg_catalog.pg_sleep(1)",
            "select pg_catalog.\"pg_sleep\"(1)",
            "select \"pg_catalog\".\"pg_advisory_lock\"(1)",
            "select pg_catalog . pg_sleep /* keep */ (1)"
    })
    void rejectsSideEffectingFunctions(String sql) {
        assertCode("FORBIDDEN_SQL_FUNCTION", sql);
    }

    @Test
    void ignoresDangerousFunctionNamesInsideLiteralsCommentsAndIdentifiersNotCalled() {
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 'pg_sleep(1)' AS text"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 'set_config(a, b, c)' AS text"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1 /* pg_sleep(1); pg_advisory_lock(1) */"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 1 -- pg_sleep(1)\n"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT pg_sleep AS sleep_name FROM t"))
                .isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT \"pg_sleep\" FROM t"))
                .isNotBlank();
    }

    @Test
    void rejectsEmptyNullOverlongAndUnbalancedInput() {
        assertCode("EMPTY_SQL", "   ");
        assertCode("EMPTY_SQL", "-- just a comment");
        assertCode("EMPTY_SQL", null);
        assertCode("INVALID_SQL", "select (1");
        assertCode("INVALID_SQL", "select 1)");
        assertCode("INVALID_SQL", "select 1\0");
        assertCode("SQL_TOO_LONG", "select '" + "a".repeat(ReadOnlySqlValidator.MAX_SQL_LENGTH) + "'");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "select 1 into outfile '/tmp/x'",
            "select load from t",
            "select 1 into dumpfile '/tmp/x'",
            "select 1 from t where kill = 1",
            "select handler from t",
            "select * from t where x = '\\' union select 1 -- '",
    })
    void postgresDefaultRefusesNewKeywordsAndBackslashAmbiguity(String sql) {
        SpringLensException ex = catchThrowableOfType(() -> ReadOnlySqlValidator.validateAndClean(sql), SpringLensException.class);
        assertThat(ex).as("SQL: %s", sql).isNotNull();
    }

    @Test
    void replaceIsAllowedOnlyAsAFunctionCall() {
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT replace(name, 'a', 'b') FROM t")).isNotBlank();
        assertCode("FORBIDDEN_SQL_KEYWORD", "SELECT 1 AS replace");
        assertCode("FORBIDDEN_SQL_KEYWORD", "select * from t where a = 1 rename x");
    }

    @Test
    void mysqlDialectRejectsExecutableCommentsAndDangerousFunctions() {
        DatabaseDialect mysql = new MySqlDialect();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT `id`, \"txt\" FROM `orders` # comment", mysql)).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT /*+ NO_ICP(t) */ id FROM t", mysql)).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT 'sleep(1)', `sleep` FROM t", mysql)).isNotBlank();
        assertCode("INVALID_SQL", "SELECT 1 /*! , sleep(5) */", mysql);
        assertCode("INVALID_SQL", "SELECT 1 /*!50000 UNION SELECT load_file('/etc/passwd') */", mysql);
        assertCode("INVALID_SQL", "SELECT 1 /*M! , sleep(5) */", new MariaDbDialect());
        assertCode("INVALID_SQL", "SELECT 'it\\'s'", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT sleep(5)", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT BENCHMARK(1000000, md5('x'))", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT `sleep`(5)", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT \"sleep\"(5)", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT mysql.sleep(5)", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT get_lock('x', 10)", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT 1--sleep(5)", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT 1 /* /* */ , sleep(5) /* */", mysql);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT nextval(s)", new MariaDbDialect());
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT NEXT VALUE FOR s", new MariaDbDialect());
        assertCode("FORBIDDEN_SQL_KEYWORD", "SELECT * FROM t INTO OUTFILE '/tmp/x'", mysql);
        assertCode("FORBIDDEN_SQL_KEYWORD", "SELECT * FROM t LOCK IN SHARE MODE", mysql);
        assertCode("FORBIDDEN_LOCKING_CLAUSE", "SELECT * FROM t FOR UPDATE", mysql);
        // A PostgreSQL-only function is harmless on MySQL, where the name means nothing special.
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT id FROM t WHERE pg_sleep = 1", mysql)).isNotBlank();
    }

    @Test
    void oracleDialectHandlesAlternativeQuotingAndPackages() {
        DatabaseDialect oracle = new OracleDialect();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT q'[it's; delete]' FROM dual", oracle)).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT dbms_xplan.display_cursor FROM dual", oracle)).isNotBlank();
        assertThat(ReadOnlySqlValidator.validateAndClean("SELECT upper(name), t.currval FROM t", oracle)).isNotBlank();
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT dbms_lock.sleep(5) FROM dual", oracle);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT SYS.DBMS_SESSION.SLEEP(5) FROM dual", oracle);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT \"SYS\".\"UTL_HTTP\".\"REQUEST\"('http://x') FROM dual", oracle);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT utl_inaddr.get_host_address FROM dual", oracle);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT orders_seq.NEXTVAL FROM dual", oracle);
        assertCode("FORBIDDEN_SQL_FUNCTION", "SELECT q'{'}', dbms_lock.sleep(1) FROM dual", oracle);
        assertCode("INVALID_SQL", "SELECT q'[open FROM dual", oracle);
        assertCode("MULTI_STATEMENT_NOT_ALLOWED",
                "WITH FUNCTION f RETURN NUMBER IS BEGIN RETURN 1; END; SELECT f FROM dual", oracle);
    }

    private static void assertCode(String expectedCode, String sql) {
        SpringLensException ex = catchThrowableOfType(() -> ReadOnlySqlValidator.validateAndClean(sql), SpringLensException.class);
        assertThat(ex).as("SQL: %s", sql).isNotNull();
        assertThat(ex.getCode()).as("SQL: %s", sql).isEqualTo(expectedCode);
    }

    private static void assertCode(String expectedCode, String sql, DatabaseDialect dialect) {
        SpringLensException ex = catchThrowableOfType(
                () -> ReadOnlySqlValidator.validateAndClean(sql, dialect), SpringLensException.class);
        assertThat(ex).as("SQL (%s): %s", dialect.getName(), sql).isNotNull();
        assertThat(ex.getCode()).as("SQL (%s): %s", dialect.getName(), sql).isEqualTo(expectedCode);
    }
}
