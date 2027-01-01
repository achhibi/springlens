package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.ReadOnlyJdbcExecutor.ConnectionFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class SqlExplainServiceTest {

    private static final String PLAN_JSON = """
            [
              {
                "Plan": {
                  "Node Type": "Seq Scan",
                  "Relation Name": "orders",
                  "Startup Cost": 0.0,
                  "Total Cost": 10.5,
                  "Plan Rows": 5,
                  "Plan Width": 8,
                  "Actual Rows": 5,
                  "Actual Loops": 1,
                  "Shared Hit Blocks": 3
                },
                "Planning Time": 0.1,
                "Execution Time": 0.5
              }
            ]
            """;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ConnectionFactory connectionFactory;
    private Connection connection;
    private PreparedStatement statement;
    private static String lastSql;
    private ResultSet resultSet;
    private SqlExplainService service;

    @BeforeEach
    void setUp() throws Exception {
        SpringLensProperties properties = new SpringLensProperties();
        properties.setDbUrl("jdbc:postgresql://localhost:5432/app");
        properties.setDbUser("reader");
        properties.setDbPassword("secret");
        connectionFactory = mock(ConnectionFactory.class);
        connection = mock(Connection.class);
        statement = mock(PreparedStatement.class);
        resultSet = mock(ResultSet.class);
        when(connectionFactory.open(anyString(), anyString(), anyString())).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenAnswer(invocation -> {
            lastSql = invocation.getArgument(0);
            return statement;
        });
        when(statement.executeQuery()).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true, false);
        when(resultSet.getString(1)).thenReturn(PLAN_JSON);
        ReadOnlyJdbcExecutor executor = new ReadOnlyJdbcExecutor(properties, new LocalhostGuard(), connectionFactory);
        service = new SqlExplainService(executor, new ExplainPlanSynthesizer(jsonMapper), jsonMapper);
    }

    @Test
    void runsFormatJsonExplainWithoutAnalyzeAndReturnsSynthesizedPlan() throws Exception {
        ObjectNode out = service.explain("SELECT * FROM orders WHERE id = 42;", null);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        assertThat(sql.getValue()).isEqualTo("EXPLAIN (FORMAT JSON) SELECT * FROM orders WHERE id = 42");
        verify(statement).setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);

        assertThat(out.get("analyze").asBoolean()).isFalse();
        assertThat(out.has("executionTimeMs")).isFalse();
        assertThat(out.has("rowsScanned")).isFalse();
        assertThat(out.get("estimatedCost").get("total").asDouble()).isEqualTo(10.5);
        assertThat(out.get("seqScans").size()).isEqualTo(1);
        assertThat(out.get("sql").asString()).isEqualTo("select * from orders where id = ?");

        InOrder tx = inOrder(connection);
        tx.verify(connection).setReadOnly(true);
        tx.verify(connection).setAutoCommit(false);
        tx.verify(connection).rollback();
        tx.verify(connection).close();
    }

    @Test
    void runsAnalyzeBuffersFormatJsonExplainWhenAnalyzeIsTrue() throws Exception {
        ObjectNode out = service.explain("select * from orders where status = 'NEW'", true);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        assertThat(sql.getValue())
                .isEqualTo("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) select * from orders where status = 'NEW'");

        assertThat(out.get("analyze").asBoolean()).isTrue();
        assertThat(out.get("executionTimeMs").asDouble()).isEqualTo(0.5);
        assertThat(out.get("rowsScanned").asLong()).isEqualTo(5L);
        assertThat(out.get("buffers").get("sharedHit").asLong()).isEqualTo(3L);
        assertThat(out.get("sql").asString()).isEqualTo("select * from orders where status = ?");
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void rejectsWritableAndMultiStatementSqlBeforeOpeningAConnection() {
        SpringLensException delete = catchThrowableOfType(
                () -> service.explain("DELETE FROM orders", true), SpringLensException.class);
        assertThat(delete.getCode()).isEqualTo("ONLY_SELECT_ALLOWED");

        SpringLensException multi = catchThrowableOfType(
                () -> service.explain("select 1; drop table orders", false), SpringLensException.class);
        assertThat(multi.getCode()).isEqualTo("MULTI_STATEMENT_NOT_ALLOWED");

        SpringLensException function = catchThrowableOfType(
                () -> service.explain("select nextval('orders_id_seq')", true), SpringLensException.class);
        assertThat(function.getCode()).isEqualTo("FORBIDDEN_SQL_FUNCTION");

        SpringLensException locking = catchThrowableOfType(
                () -> service.explain("select * from orders for update", true), SpringLensException.class);
        assertThat(locking.getCode()).isEqualTo("FORBIDDEN_LOCKING_CLAUSE");

        SpringLensException cte = catchThrowableOfType(
                () -> service.explain("with x as (update orders set status = 'X' returning *) select * from x", true),
                SpringLensException.class);
        assertThat(cte.getCode()).isEqualTo("FORBIDDEN_SQL_KEYWORD");

        verifyNoInteractions(connectionFactory);
    }

    @Test
    void emptyExplainResultIsReported() throws Exception {
        when(resultSet.next()).thenReturn(false);

        SpringLensException ex = catchThrowableOfType(
                () -> service.explain("select * from orders", false), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("EXPLAIN_NO_RESULT");
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void invalidExplainJsonIsReported() throws Exception {
        when(resultSet.getString(1)).thenReturn("not json");

        SpringLensException ex = catchThrowableOfType(
                () -> service.explain("select * from orders", false), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("INVALID_EXPLAIN_OUTPUT");
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void sqlErrorsFromPostgresAreMappedToDbError() throws Exception {
        when(statement.executeQuery())
                .thenThrow(new SQLException("relation \"missing\" does not exist", "42P01"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.explain("select * from missing", false), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("DB_ERROR");
        assertThat(ex.getMessage()).contains("42P01");
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void analyzeFlagIsOnlyTrueForBooleanTrue() throws Exception {
        service.explain("select 1", false);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(sql.capture());
        assertThat(sql.getValue()).startsWith("EXPLAIN (FORMAT JSON) ");

        verify(statement, never()).executeQuery("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) select 1");
    }
}
