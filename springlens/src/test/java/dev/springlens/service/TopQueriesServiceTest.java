package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.ReadOnlyJdbcExecutor.ConnectionFactory;
import dev.springlens.service.ReadOnlyJdbcExecutor.SqlWork;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class TopQueriesServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ReadOnlyJdbcExecutor executor;
    private TopQueriesService service;
    private Connection connection;
    private PreparedStatement statement;
    private static String lastSql;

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
        when(statement.executeQuery()).thenReturn(mock(ResultSet.class));
        executor = new ReadOnlyJdbcExecutor(properties, new LocalhostGuard(), connectionFactory);
        service = new TopQueriesService(executor, jsonMapper);
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            row.put((String) keyValues[i], keyValues[i + 1]);
        }
        return row;
    }

    private static ResultSet resultSetFor(List<Map<String, Object>> rows) throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        int[] index = { -1 };
        when(rs.next()).thenAnswer(invocation -> ++index[0] < rows.size());
        when(rs.getString(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return value == null ? null : value.toString();
        });
        when(rs.getLong(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return value == null ? 0L : ((Number) value).longValue();
        });
        when(rs.getDouble(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return value == null ? 0.0 : ((Number) value).doubleValue();
        });
        return rs;
    }

    private void stubStatQueries(List<Map<String, Object>> rows) throws Exception {
        when(statement.executeQuery()).thenAnswer(invocation -> resultSetFor(rows));
    }

    private static List<Map<String, Object>> standardRows() {
        return List.of(
                row("query_id", "101", "query", "select * from orders where id = 1", "calls", 5L,
                        "total_exec_time_ms", 10.0, "mean_exec_time_ms", 2.0, "rows_returned", 100L),
                row("query_id", "101", "query", "select * from orders where id = 1", "calls", 5L,
                        "total_exec_time_ms", 10.0, "mean_exec_time_ms", 2.0, "rows_returned", 100L),
                row("query_id", "202", "query", "select id from orders", "calls", 2L,
                        "total_exec_time_ms", 1.0, "mean_exec_time_ms", 0.5, "rows_returned", 3L),
                row("query_id", "303", "query", "select 1", "calls", 1L,
                        "total_exec_time_ms", 100.0, "mean_exec_time_ms", 100.0, "rows_returned", 0L));
    }

    @Test
    void aggregatesDuplicateQueriesByNormalizedSqlAndSortsByTotalTime() throws Exception {
        stubStatQueries(standardRows());

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("orderBy").asString()).isEqualTo("totalTime");
        assertThat(out.get("filters").get("minCalls").asInt()).isEqualTo(1);
        assertThat(out.get("filters").get("limit").asInt()).isEqualTo(20);
        assertThat(out.get("rowsLoaded").asInt()).isEqualTo(4);
        assertThat(out.get("distinctQueryCount").asInt()).isEqualTo(3);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(3);
        assertThat(out.get("count").asInt()).isEqualTo(3);
        assertThat(out.get("truncated").asBoolean()).isFalse();

        JsonNode queries = out.get("queries");
        assertThat(queries.size()).isEqualTo(3);
        assertThat(queries.get(0).get("query").asString()).isEqualTo("select ?");
        assertThat(queries.get(0).get("calls").asInt()).isEqualTo(1);
        assertThat(queries.get(0).get("totalTimeMs").asDouble()).isEqualTo(100.0);
        assertThat(queries.get(0).get("meanTimeMs").asDouble()).isEqualTo(100.0);
        assertThat(queries.get(0).get("rows").asLong()).isEqualTo(0);
        assertThat(queries.get(1).get("query").asString()).isEqualTo("select * from orders where id = ?");
        assertThat(queries.get(1).get("calls").asInt()).isEqualTo(10);
        assertThat(queries.get(1).get("totalTimeMs").asDouble()).isEqualTo(20.0);
        assertThat(queries.get(1).get("meanTimeMs").asDouble()).isEqualTo(2.0);
        assertThat(queries.get(1).get("rows").asLong()).isEqualTo(200);
        assertThat(queries.get(2).get("query").asString()).isEqualTo("select id from orders");
    }

    @Test
    void acceptsTotalTimeAliasesAndMeanTimeOrdersByMeanTime() throws Exception {
        stubStatQueries(standardRows());

        ObjectNode byMean = service.inspect("mean_time", null, null);

        assertThat(byMean.get("orderBy").asString()).isEqualTo("meanTime");
        JsonNode queries = byMean.get("queries");
        assertThat(queries.get(0).get("query").asString()).isEqualTo("select ?");
        assertThat(queries.get(0).get("meanTimeMs").asDouble()).isEqualTo(100.0);
        assertThat(queries.get(1).get("query").asString()).isEqualTo("select * from orders where id = ?");
        assertThat(queries.get(1).get("meanTimeMs").asDouble()).isEqualTo(2.0);
        assertThat(queries.get(2).get("query").asString()).isEqualTo("select id from orders");
        assertThat(queries.get(2).get("meanTimeMs").asDouble()).isEqualTo(0.5);
    }

    @Test
    void appliesMinCallsAndLimitInJava() throws Exception {
        stubStatQueries(standardRows());

        ObjectNode out = service.inspect(null, 3, 1);

        assertThat(out.get("filters").get("minCalls").asInt()).isEqualTo(3);
        assertThat(out.get("filters").get("limit").asInt()).isEqualTo(1);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(out.get("count").asInt()).isEqualTo(1);
        assertThat(out.get("queries").size()).isEqualTo(1);
        assertThat(out.get("queries").get(0).get("query").asString()).isEqualTo("select * from orders where id = ?");
    }

    @Test
    void rejectsInvalidOrderByAndOutOfBoundsIntegers() {
        for (String invalid : List.of("bogus", "cost")) {
            SpringLensException ex = catchThrowableOfType(
                    () -> service.inspect(invalid, null, null), SpringLensException.class);
            assertThat(ex.getCode()).isEqualTo("INVALID_ARGUMENT");
        }
        for (Integer invalid : new Integer[] { 0, TopQueriesService.MAX_MIN_CALLS + 1 }) {
            SpringLensException ex = catchThrowableOfType(
                    () -> service.inspect(null, invalid, null), SpringLensException.class);
            assertThat(ex.getCode()).isEqualTo("INVALID_ARGUMENT");
        }
        for (Integer invalid : new Integer[] { 0, TopQueriesService.MAX_LIMIT + 1 }) {
            SpringLensException ex = catchThrowableOfType(
                    () -> service.inspect(null, null, invalid), SpringLensException.class);
            assertThat(ex.getCode()).isEqualTo("INVALID_ARGUMENT");
        }
    }

    @Test
    void translatesMissingPgStatStatementsViewToUnavailableCode() throws Exception {
        when(statement.executeQuery())
                .thenThrow(new SQLException("relation \"pg_stat_statements\" does not exist", "42P01"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.inspect(null, null, null), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("PG_STAT_STATEMENTS_UNAVAILABLE");
        assertThat(ex.getMessage()).contains("pg_stat_statements is not available");
        assertThat(ex.getHint()).contains("CREATE EXTENSION pg_stat_statements");
    }

    @Test
    void detectsUnavailableViewFromSqlStateEvenWhenMessageDoesNotMentionIt() {
        ReadOnlyJdbcExecutor failing = mock(ReadOnlyJdbcExecutor.class);
        for (String state : List.of("42P01", "55000")) {
            SpringLensException failure = new SpringLensException(ErrorCodes.DB_ERROR, "engine rejected query", null,
                    new SQLException("engine rejected query", state));
            doThrow(failure).when(failing).execute(any(SqlWork.class));
            TopQueriesService failingService = new TopQueriesService(failing, jsonMapper);

            SpringLensException ex = catchThrowableOfType(
                    () -> failingService.inspect(null, null, null), SpringLensException.class);

            assertThat(ex).as("SQLState %s", state).isNotNull();
            assertThat(ex.getCode()).as("SQLState %s", state).isEqualTo("PG_STAT_STATEMENTS_UNAVAILABLE");
        }

        SpringLensException nonSqlFailure = new SpringLensException(ErrorCodes.DB_ERROR, "SQLState 55000: fallback");
        ReadOnlyJdbcExecutor fallback = mock(ReadOnlyJdbcExecutor.class);
        doThrow(nonSqlFailure).when(fallback).execute(any(SqlWork.class));
        SpringLensException fallbackEx = catchThrowableOfType(
                () -> new TopQueriesService(fallback, jsonMapper).inspect(null, null, null), SpringLensException.class);
        assertThat(fallbackEx.getCode()).isEqualTo("PG_STAT_STATEMENTS_UNAVAILABLE");
    }

    @Test
    void translatesOtherSqlErrorsToDbError() throws Exception {
        when(statement.executeQuery())
                .thenThrow(new SQLException("syntax error at or near", "42601"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.inspect(null, null, null), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("DB_ERROR");
    }

    @Test
    void reportsEmptyResultSetWhenNoQueryIsAvailable() throws Exception {
        stubStatQueries(List.of());

        ObjectNode out = service.inspect(null, null, null);

        assertThat(out.get("rowsLoaded").asInt()).isZero();
        assertThat(out.get("distinctQueryCount").asInt()).isZero();
        assertThat(out.get("count").asInt()).isZero();
        assertThat(out.get("queries").size()).isZero();
    }
}
