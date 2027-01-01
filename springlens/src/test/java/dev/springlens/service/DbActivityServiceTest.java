package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.ReadOnlyJdbcExecutor.ConnectionFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DbActivityServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ReadOnlyJdbcExecutor executor;
    private Connection connection;
    private PreparedStatement statement;
    private static String lastSql;
    private DbActivityService service;
    private ReadOnlyJdbcExecutor mockExecutor;

    @BeforeEach
    void setUp() throws Exception {
        SpringLensProperties properties = new SpringLensProperties();
        properties.setDbUrl("jdbc:postgresql://localhost:5432/app");
        properties.setDbUser("reader");
        properties.setDbPassword("db-secret");
        ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
        connection = mock(Connection.class);
        statement = mock(PreparedStatement.class);
        when(connectionFactory.open(anyString(), anyString(), anyString())).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenAnswer(invocation -> {
            lastSql = invocation.getArgument(0);
            return statement;
        });
        when(statement.executeQuery()).thenAnswer(invocation -> resultSetFor(lastSql));
        executor = new ReadOnlyJdbcExecutor(properties, new LocalhostGuard(), connectionFactory);
        service = new DbActivityService(executor, jsonMapper);
        mockExecutor = mock(ReadOnlyJdbcExecutor.class);
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            row.put((String) keyValues[i], keyValues[i + 1]);
        }
        return row;
    }

    private static ResultSet resultSet(List<Map<String, Object>> rows) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        int[] index = { -1 };
        when(rs.next()).thenAnswer(invocation -> ++index[0] < rows.size());
        when(rs.getString(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return value == null ? null : value.toString();
        });
        when(rs.getInt(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return value == null ? 0 : ((Number) value).intValue();
        });
        when(rs.getObject(anyString())).thenAnswer(invocation -> rows.get(index[0])
                .get(invocation.getArgument(0, String.class)));
        return rs;
    }

    private static ResultSet resultSetFor(String sql) throws SQLException {
        if (sql.contains("FROM pg_locks")) {
            return resultSet(List.of(
                    row("blocked_pid", 201, "blocking_pid", 202, "blocked_mode", "RowExclusiveLock",
                            "blocking_mode", "AccessShareLock", "lock_type", "relation",
                            "blocked_query", "update orders set status = 'PAID' where id = 42",
                            "blocking_query", "select * from orders where id = 42 and token = 'abc123'"),
                    row("blocked_pid", 201, "blocking_pid", 202, "blocked_mode", "RowExclusiveLock",
                            "blocking_mode", "AccessShareLock", "lock_type", "relation",
                            "blocked_query", "update orders set status = 'PAID' where id = 42",
                            "blocking_query", "select * from orders where id = 42 and token = 'abc123'"),
                    row("blocked_pid", 203, "blocking_pid", 204, "blocked_mode", "ShareLock",
                            "blocking_mode", "ExclusiveLock", "lock_type", "transactionid",
                            "blocked_query", "<insufficient privilege>", "blocking_query", null)));
        }
        if (sql.contains("FROM pg_stat_activity")) {
            return resultSet(List.of(
                    row("pid", 101, "datname", "app", "usename", "reader", "application_name", "order-service",
                            "client_addr", "127.0.0.1", "state", "active", "wait_event_type", "Client",
                            "wait_event", "ClientRead", "duration_ms", 1500.7,
                            "query", "select * from orders where id = 42 and email = 'alice@example.com'"),
                    row("pid", 102, "datname", "app", "usename", "reader", "application_name", "order-service",
                            "client_addr", "127.0.0.1", "state", "idle in transaction", "wait_event_type", "Client",
                            "wait_event", "ClientRead", "duration_ms", 5000L,
                            "query", "update orders set status = 'PAID' where id = 1"),
                    row("pid", 103, "datname", "app", "usename", "reader", "application_name", "batch-job",
                            "client_addr", null, "state", "idle in transaction (aborted)", "wait_event_type", null,
                            "wait_event", null, "duration_ms", 100L,
                            "query", "select 1"),
                    row("pid", 104, "datname", "app", "usename", "reader",
                            "application_name", "app password=supersecret", "client_addr", "127.0.0.1",
                            "state", "active", "wait_event_type", "Lock", "wait_event", "relation",
                            "duration_ms", 20000.4, "query", "<insufficient privilege>")));
        }
        throw new SQLException("Unexpected SQL in test: " + sql);
    }

    @Test
    void returnsSessionsSortedByDurationWithNormalizedQueriesAndBlockingEdges() throws Exception {
        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("filters").get("minDurationMs").asInt()).isZero();
        assertThat(out.get("filters").get("includeIdleInTransaction").asBoolean()).isTrue();
        assertThat(out.get("filters").get("maxRows").asInt()).isEqualTo(DbActivityService.DEFAULT_ROWS);
        JsonNode counts = out.get("counts");
        assertThat(counts.get("sessionsLoaded").asInt()).isEqualTo(4);
        assertThat(counts.get("matched").asInt()).isEqualTo(4);
        assertThat(counts.get("returned").asInt()).isEqualTo(4);
        assertThat(counts.get("active").asInt()).isEqualTo(2);
        assertThat(counts.get("idleInTransaction").asInt()).isEqualTo(2);
        assertThat(counts.get("blockingEdges").asInt()).isEqualTo(2);
        assertThat(out.get("truncated").asBoolean()).isFalse();

        JsonNode sessions = out.get("sessions");
        assertThat(sessions.size()).isEqualTo(4);
        assertThat(sessions.get(0).get("pid").asInt()).isEqualTo(104);
        assertThat(sessions.get(0).get("durationMs").asLong()).isEqualTo(20000L);
        assertThat(sessions.get(0).get("query").asString()).isEqualTo("<insufficient privilege>");
        assertThat(sessions.get(0).get("applicationName").asString()).contains("***MASKED***")
                .doesNotContain("supersecret");
        assertThat(sessions.get(1).get("pid").asInt()).isEqualTo(102);
        assertThat(sessions.get(1).get("state").asString()).isEqualTo("idle in transaction");
        assertThat(sessions.get(1).get("query").asString())
                .isEqualTo("update orders set status = ? where id = ?");
        assertThat(sessions.get(2).get("pid").asInt()).isEqualTo(101);
        assertThat(sessions.get(2).get("durationMs").asLong()).isEqualTo(1501L);
        assertThat(sessions.get(2).get("query").asString())
                .isEqualTo("select * from orders where id = ? and email = ?");
        assertThat(sessions.get(2).get("query").asString()).doesNotContain("alice@example.com", "42");
        assertThat(sessions.get(3).get("pid").asInt()).isEqualTo(103);
        assertThat(sessions.get(3).has("waitEvent")).isFalse();

        JsonNode blocking = out.get("blocking");
        assertThat(blocking.get("totalCount").asInt()).isEqualTo(2);
        assertThat(blocking.get("truncated").asBoolean()).isFalse();
        JsonNode edges = blocking.get("edges");
        assertThat(edges.size()).isEqualTo(2);
        assertThat(edges.get(0).get("blockedPid").asInt()).isEqualTo(201);
        assertThat(edges.get(0).get("blockingPid").asInt()).isEqualTo(202);
        assertThat(edges.get(0).get("lockType").asString()).isEqualTo("relation");
        assertThat(edges.get(0).get("blockedMode").asString()).isEqualTo("RowExclusiveLock");
        assertThat(edges.get(0).get("blockingMode").asString()).isEqualTo("AccessShareLock");
        assertThat(edges.get(0).get("blockedQuery").asString())
                .isEqualTo("update orders set status = ? where id = ?");
        assertThat(edges.get(0).get("blockingQuery").asString())
                .isEqualTo("select * from orders where id = ? and token = ?");
        assertThat(edges.get(0).toString()).doesNotContain("abc123", "PAID", "42");
        assertThat(edges.get(1).get("blockedQuery").asString()).isEqualTo("<insufficient privilege>");
        assertThat(edges.get(1).has("blockingQuery")).isFalse();

        verify(connection).setReadOnly(true);
        verify(connection).setAutoCommit(false);
        verify(connection).rollback();
        verify(connection).close();
        verify(statement, atLeastOnce()).setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
    }

    @Test
    void appliesDurationIdleAndRowFiltersInJavaWithoutConcatenatingIntoSql() throws Exception {
        ObjectNode filtered = service.inspect(2000, false, 10);

        JsonNode sessions = filtered.get("sessions");
        assertThat(sessions.size()).isEqualTo(1);
        assertThat(sessions.get(0).get("pid").asInt()).isEqualTo(104);
        assertThat(filtered.get("counts").get("matched").asInt()).isEqualTo(1);
        assertThat(filtered.get("counts").get("idleInTransaction").asInt()).isZero();
        assertThat(filtered.get("counts").get("active").asInt()).isEqualTo(1);

        ObjectNode withIdle = service.inspect(2000, true, 1);
        assertThat(withIdle.get("counts").get("matched").asInt()).isEqualTo(2);
        assertThat(withIdle.get("counts").get("returned").asInt()).isEqualTo(1);
        assertThat(withIdle.get("sessions").size()).isEqualTo(1);
        assertThat(withIdle.get("sessions").get(0).get("pid").asInt()).isEqualTo(104);
        assertThat(withIdle.get("truncated").asBoolean()).isTrue();

        ArgumentCaptor<String> sqls = ArgumentCaptor.forClass(String.class);
        verify(connection, atLeastOnce()).prepareStatement(sqls.capture());
        List<String> executed = new ArrayList<>(sqls.getAllValues());
        assertThat(executed).hasSize(4);
        for (String sql : executed) {
            assertThat(sql).doesNotContain("2000").doesNotContain("LIMIT").doesNotContain("minDuration");
        }
    }

    @Test
    void rejectsInvalidArgumentsBeforeOpeningDatabaseConnection() {
        mockExecutor = mock(ReadOnlyJdbcExecutor.class);
        DbActivityService guarded = new DbActivityService(mockExecutor, jsonMapper);

        for (Integer invalid : new Integer[] { -1, DbActivityService.MAX_MIN_DURATION_MS + 1 }) {
            SpringLensException ex = catchThrowableOfType(
                    () -> guarded.inspect(invalid, null, null), SpringLensException.class);
            assertThat(ex.getCode()).isEqualTo("INVALID_ARGUMENT");
        }
        for (Integer invalid : new Integer[] { 0, DbActivityService.MAX_ROWS + 1 }) {
            SpringLensException ex = catchThrowableOfType(
                    () -> guarded.inspect(null, null, invalid), SpringLensException.class);
            assertThat(ex.getCode()).isEqualTo("INVALID_ARGUMENT");
        }
        org.mockito.Mockito.verify(mockExecutor, org.mockito.Mockito.never()).execute(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void handlesNullQueryBlankFieldsAndStringDurations() throws Exception {
        doAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("FROM pg_locks")) {
                return resultSet(List.of());
            }
            return resultSet(List.of(
                    row("pid", 301, "datname", "app", "usename", "reader", "application_name", null,
                            "client_addr", null, "state", "active", "wait_event_type", null, "wait_event", null,
                            "duration_ms", "1234.6", "query", null),
                    row("pid", 302, "datname", "app", "usename", "reader", "application_name", null,
                            "client_addr", null, "state", "active", "wait_event_type", null, "wait_event", null,
                            "duration_ms", null, "query", "   ")));
        }).when(statement).executeQuery();

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("sessions").size()).isEqualTo(2);
        assertThat(out.get("sessions").get(0).get("durationMs").asLong()).isEqualTo(1235L);
        assertThat(out.get("sessions").get(0).has("query")).isFalse();
        assertThat(out.get("sessions").get(1).get("durationMs").asLong()).isZero();
        assertThat(out.get("sessions").get(1).has("query")).isFalse();
        assertThat(out.get("blocking").get("totalCount").asInt()).isZero();
    }

    @Test
    void handlesInsufficientPrivilegeVariantAndLongQueryTruncation() throws Exception {
        String longQuery = "select " + "x".repeat(DbActivityService.MAX_ROWS * 100);
        doAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("FROM pg_locks")) {
                return resultSet(List.of());
            }
            return resultSet(List.of(
                    row("pid", 401, "datname", "app", "usename", "reader", "application_name", "a",
                            "client_addr", "127.0.0.1", "state", "active", "wait_event_type", null,
                            "wait_event", null, "duration_ms", 10L, "query",
                            "<insufficient privilege> SELECT * FROM secret"),
                    row("pid", 402, "datname", "app", "usename", "reader", "application_name", "a",
                            "client_addr", "127.0.0.1", "state", "active", "wait_event_type", null,
                            "wait_event", null, "duration_ms", 5L, "query", longQuery)));
        }).when(statement).executeQuery();

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("sessions").get(0).get("query").asString()).isEqualTo("<insufficient privilege>");
        String truncated = out.get("sessions").get(1).get("query").asString();
        assertThat(truncated).hasSize(2000).endsWith("...");
    }
}
