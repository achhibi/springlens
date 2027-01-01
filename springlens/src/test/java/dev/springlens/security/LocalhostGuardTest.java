package dev.springlens.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.net.URI;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import dev.springlens.service.dialect.MariaDbDialect;
import dev.springlens.service.dialect.MySqlDialect;
import dev.springlens.service.dialect.OracleDialect;

class LocalhostGuardTest {

    private final LocalhostGuard strict = new LocalhostGuard();
    private final LocalhostGuard permissive = new LocalhostGuard(true);

    @Test
    void acceptsLocalhostAndLoopbackForHttp() {
        assertThat(strict.validateHttpUri("http://localhost:8080", "target").getHost()).isEqualTo("localhost");
        assertThat(strict.validateHttpUri("https://localhost/actuator", "actuator").getScheme()).isEqualTo("https");
        assertThat(strict.validateHttpUri("http://127.0.0.1:8080/api?x=1", "target").getPort()).isEqualTo(8080);
        assertThat(strict.validateHttpUri("http://LOCALHOST:8080", "target").getHost()).isEqualToIgnoringCase("localhost");
    }

    @Test
    void blocksNonLocalhostHttpTargetsByDefault() {
        for (String url : List.of(
                "http://example.com:8080",
                "http://127.0.0.2:8080",
                "http://[::1]:8080",
                "http://localhost.evil.com:8080",
                "http://localhost.:8080",
                "http://0.0.0.0:8080",
                "http://2130706433:8080")) {
            SpringLensException ex = catchThrowableOfType(() -> strict.validateHttpUri(url, "target"), SpringLensException.class);
            assertThat(ex).as("URL %s", url).isNotNull();
            assertThat(ex.getCode()).as("URL %s", url).isEqualTo("NON_LOCALHOST_BLOCKED");
        }
    }

    @Test
    void rejectsMalformedOrDangerousHttpUrls() {
        assertCode("INVALID_URL", () -> strict.validateHttpUri(null, "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("   ", "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("ftp://localhost/file", "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("/relative", "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("http://user:password@localhost:8080", "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("http://localhost:8080/#fragment", "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("http://localhost:99999", "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("http://localhost:0", "target"));
        assertCode("INVALID_URL", () -> strict.validateHttpUri("http://localhost:80 80", "target"));
    }

    @Test
    void onlyLiteralTrueAllowsNonLocalhost() {
        // The flag is converted to a boolean by SpringLensProperties, but the guard itself must be strict.
        assertThat(strict.allowsNonLocalhost()).isFalse();
        assertCode("NON_LOCALHOST_BLOCKED", () -> strict.validateHttpUri("http://db.internal:8080", "target"));
        URI uri = permissive.validateHttpUri("http://db.internal:8080", "target");
        assertThat(uri.getHost()).isEqualTo("db.internal");
        // Even in permissive mode credentials, fragments and non-HTTP schemes remain rejected.
        assertCode("INVALID_URL", () -> permissive.validateHttpUri("http://user:pw@db.internal", "target"));
        assertCode("INVALID_URL", () -> permissive.validateHttpUri("file:///etc/passwd", "target"));
    }

    @Test
    void acceptsLocalPostgresJdbcUrls() {
        strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app");
        strict.validateJdbcUrl("jdbc:postgresql://127.0.0.1:5432/app");
        strict.validateJdbcUrl("jdbc:postgresql://localhost/app?ssl=false&ApplicationName=springlens");
        strict.validateJdbcUrl("jdbc:postgresql:///app");
        strict.validateJdbcUrl("jdbc:postgresql:app");
        strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app?user=reader");
    }

    @Test
    void blocksNonLocalPostgresJdbcUrls() {
        for (String url : List.of(
                "jdbc:postgresql://evil.com:5432/app",
                "jdbc:postgresql://localhost.evil.com:5432/app",
                "jdbc:postgresql://127.0.0.2:5432/app",
                "jdbc:postgresql://[::1]:5432/app",
                "jdbc:postgresql://10.0.0.5/app")) {
            assertCode("NON_LOCALHOST_DB_BLOCKED", () -> strict.validateJdbcUrl(url));
        }
    }

    @Test
    void rejectsNonPostgresMultiHostAndHostOverridingParameters() {
        // A MySQL URL does not match the configured (default PostgreSQL) dialect; H2 is not supported at all.
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("jdbc:mysql://localhost:3306/app"));
        try { SpringLensException ex = catchThrowableOfType(() -> strict.validateJdbcUrl("jdbc:h2:mem:test"), SpringLensException.class); assertThat(ex).isNotNull(); assertThat(ex.getCode()).isEqualTo("UNSUPPORTED_DB"); } catch (Throwable t) { throw new AssertionError("Expected UNSUPPORTED_DB, got: " + (t.getClass().getName() + ": " + t.getMessage())); }
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("postgresql://localhost/app"));
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432,localhost:5433/app"));
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432,evil.com:5432/app"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app?host=evil.com"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app?pghost=evil.com"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app?loadBalanceHosts=true"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app?targetServerType=primary"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app?HOST=evil.com"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> strict.validateJdbcUrl("jdbc:postgresql:app?pghost=evil.com"));
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:99999/app"));
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:abc/app"));
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app\n?pghost=evil.com"));
        assertCode("INVALID_JDBC_URL", () -> strict.validateJdbcUrl("jdbc:postgresql://localhost:5432/app#frag"));
    }

    @Test
    void permissiveModeAllowsRemotePostgresButStillRejectsHostOverrides() {
        permissive.validateJdbcUrl("jdbc:postgresql://db.internal:5432/app");
        assertCode("FORBIDDEN_JDBC_PARAM", () -> permissive.validateJdbcUrl("jdbc:postgresql://db.internal:5432/app?host=other"));
        // Lifting the host restriction never lifts the dialect check: a MySQL URL does not match PostgreSQL.
        assertCode("INVALID_JDBC_URL", () -> permissive.validateJdbcUrl("jdbc:mysql://db.internal:3306/app"));
    }

    @Test
    void mysqlAndMariaDbGuardsEnforceLocalScopeAndDangerousParameters() {
        LocalhostGuard mysql = new LocalhostGuard(false, new MySqlDialect());
        LocalhostGuard mysqlPermissive = new LocalhostGuard(true, new MySqlDialect());
        LocalhostGuard mariadb = new LocalhostGuard(false, new MariaDbDialect());

        mysql.validateJdbcUrl("jdbc:mysql://localhost:3306/shop?useSSL=false");
        mariadb.validateJdbcUrl("jdbc:mariadb://127.0.0.1:3306/shop");
        assertCode("NON_LOCALHOST_DB_BLOCKED", () -> mysql.validateJdbcUrl("jdbc:mysql://db.internal:3306/shop"));
        mysqlPermissive.validateJdbcUrl("jdbc:mysql://db.internal:3306/shop");

        // Credentials in the authority, multi-host and key-value host syntaxes stay refused in permissive mode.
        assertCode("INVALID_JDBC_URL", () -> mysqlPermissive.validateJdbcUrl("jdbc:mysql://root:pw@db.internal/shop"));
        assertCode("INVALID_JDBC_URL", () -> mysqlPermissive.validateJdbcUrl("jdbc:mysql://root@db.internal/shop"));
        assertCode("INVALID_JDBC_URL", () -> mysqlPermissive.validateJdbcUrl("jdbc:mysql://a:3306,b:3306/shop"));
        assertCode("INVALID_JDBC_URL", () -> mysqlPermissive.validateJdbcUrl("jdbc:mysql:replication://a,b/shop"));
        for (String param : List.of("allowLoadLocalInfile=true", "allowUrlInLocalInfile=true",
                "allowLoadLocalInfileInPath=/", "autoDeserialize=true", "queryInterceptors=x",
                "statementInterceptors=x", "allowMultiQueries=true", "detectCustomCollations=true",
                "socketFactory=x", "ALLOW_MULTI_QUERIES=true")) {
            assertCode("FORBIDDEN_JDBC_PARAM", () -> mysqlPermissive.validateJdbcUrl("jdbc:mysql://db.internal/shop?" + param));
            assertCode("FORBIDDEN_JDBC_PARAM", () -> mariadb.validateJdbcUrl("jdbc:mariadb://localhost/shop?" + param));
        }
        assertCode("FORBIDDEN_JDBC_PARAM", () -> mariadb.validateJdbcUrl("jdbc:mariadb://localhost/shop?allowLocalInfile=true"));
        assertCode("FORBIDDEN_JDBC_PARAM", () -> mariadb.validateJdbcUrl("jdbc:mariadb://localhost/shop?initSql=DROP"));
        // A URL of another dialect than the configured one is refused.
        assertCode("INVALID_JDBC_URL", () -> mysql.validateJdbcUrl("jdbc:mariadb://localhost/shop"));
    }

    @Test
    void oracleGuardEnforcesLocalScopeOnExtractedHost() {
        LocalhostGuard oracle = new LocalhostGuard(false, new OracleDialect());
        LocalhostGuard permissive = new LocalhostGuard(true, new OracleDialect());

        oracle.validateJdbcUrl("jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
        oracle.validateJdbcUrl("jdbc:oracle:thin:@localhost:1521/XE");
        oracle.validateJdbcUrl("jdbc:oracle:thin:@127.0.0.1:1521:XE");
        oracle.validateJdbcUrl(
                "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=1521))(CONNECT_DATA=(SERVICE_NAME=XE)))");
        assertCode("NON_LOCALHOST_DB_BLOCKED", () -> oracle.validateJdbcUrl("jdbc:oracle:thin:@//db.internal:1521/XE"));
        assertCode("NON_LOCALHOST_DB_BLOCKED", () -> oracle.validateJdbcUrl(
                "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=evil.com)(PORT=1521)))"));
        permissive.validateJdbcUrl("jdbc:oracle:thin:@//db.internal:1521/XE");

        assertCode("INVALID_JDBC_URL", () -> permissive.validateJdbcUrl("jdbc:oracle:thin:scott/tiger@//db.internal:1521/XE"));
        assertCode("INVALID_JDBC_URL", () -> permissive.validateJdbcUrl("jdbc:oracle:thin:@//scott@db.internal:1521/XE"));
        for (String section : List.of("(ADDRESS_LIST=(ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=1521)))",
                "(FAILOVER=on)(ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=1521))",
                "(LOAD_BALANCE=yes)(ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=1521))")) {
            assertCode("INVALID_JDBC_URL", () -> permissive.validateJdbcUrl(
                    "jdbc:oracle:thin:@(DESCRIPTION=" + section + "(CONNECT_DATA=(SERVICE_NAME=XE)))"));
        }
    }

    private static void assertCode(String expectedCode, ThrowingRunnable action) {
        SpringLensException ex = catchThrowableOfType(action::run, SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(expectedCode);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}