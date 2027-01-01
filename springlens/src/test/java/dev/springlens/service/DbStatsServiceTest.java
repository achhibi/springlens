package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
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

class DbStatsServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private Connection connection;
    private PreparedStatement statement;
    private static String lastSql;
    private DbStatsService service;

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
        ReadOnlyJdbcExecutor executor = new ReadOnlyJdbcExecutor(properties, new LocalhostGuard(), connectionFactory);
        service = new DbStatsService(executor, jsonMapper);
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
        when(rs.getObject(anyString())).thenAnswer(invocation -> rows.get(index[0])
                .get(invocation.getArgument(0, String.class)));
        when(rs.getBoolean(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return Boolean.TRUE.equals(value);
        });
        when(rs.getTimestamp(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return value instanceof Timestamp timestamp ? timestamp : null;
        });
        return rs;
    }

    private static ResultSet resultSetFor(String sql) throws SQLException {
        if (sql.contains("FROM pg_stat_user_tables")) {
            Timestamp vacuum = Timestamp.from(Instant.parse("2026-12-29T10:00:00Z"));
            Timestamp analyze = Timestamp.from(Instant.parse("2026-12-29T10:05:00Z"));
            return resultSet(List.of(
                    row("schemaname", "public", "relname", "orders", "seq_scan", 1000L, "seq_tup_read", 50000L,
                            "idx_scan", 20L, "idx_tup_fetch", 30L, "n_live_tup", 1000L, "n_dead_tup", 250L,
                            "n_mod_since_analyze", 400L, "last_vacuum", vacuum, "last_autovacuum", null,
                            "last_analyze", analyze, "last_autoanalyze", null, "total_bytes", 1_000_000L,
                            "table_bytes", 500_000L, "index_bytes", 500_000L),
                    row("schemaname", "public", "relname", "order_items", "seq_scan", 0L, "seq_tup_read", 0L,
                            "idx_scan", 0L, "idx_tup_fetch", 0L, "n_live_tup", 0L, "n_dead_tup", 0L,
                            "n_mod_since_analyze", 0L, "last_vacuum", null, "last_autovacuum", null,
                            "last_analyze", null, "last_autoanalyze", null, "total_bytes", 0L,
                            "table_bytes", 0L, "index_bytes", 0L),
                    row("schemaname", "public", "relname", "shipments", "seq_scan", 5L, "seq_tup_read", 50L,
                            "idx_scan", 10L, "idx_tup_fetch", 10L, "n_live_tup", 100L, "n_dead_tup", 100L,
                            "n_mod_since_analyze", 2L, "last_vacuum", null, "last_autovacuum", null,
                            "last_analyze", null, "last_autoanalyze", null, "total_bytes", 200_000L,
                            "table_bytes", 100_000L, "index_bytes", 100_000L),
                    row("schemaname", "analytics", "relname", "events", "seq_scan", 3L, "seq_tup_read", 30L,
                            "idx_scan", 1L, "idx_tup_fetch", 1L, "n_live_tup", 10L, "n_dead_tup", 0L,
                            "n_mod_since_analyze", 1L, "last_vacuum", null, "last_autovacuum", null,
                            "last_analyze", null, "last_autoanalyze", null, "total_bytes", 10_000L,
                            "table_bytes", 8_000L, "index_bytes", 2_000L)));
        }
        if (sql.contains("FROM pg_stat_user_indexes")) {
            return resultSet(List.of(
                    row("schemaname", "public", "tablename", "orders", "indexrelname", "orders_pkey",
                            "idx_scan", 5000L, "idx_tup_read", 5000L, "idx_tup_fetch", 5000L,
                            "index_bytes", 100_000L, "indisunique", true, "indisprimary", true),
                    row("schemaname", "public", "tablename", "orders", "indexrelname", "idx_orders_status",
                            "idx_scan", 0L, "idx_tup_read", 0L, "idx_tup_fetch", 0L,
                            "index_bytes", 10_000L, "indisunique", false, "indisprimary", false),
                    row("schemaname", "public", "tablename", "orders", "indexrelname", "idx_orders_unique_code",
                            "idx_scan", 0L, "idx_tup_read", 0L, "idx_tup_fetch", 0L,
                            "index_bytes", 12_000L, "indisunique", true, "indisprimary", false),
                    row("schemaname", "public", "tablename", "order_items", "indexrelname", "idx_order_items_order_id",
                            "idx_scan", 12L, "idx_tup_read", 24L, "idx_tup_fetch", 24L,
                            "index_bytes", 8_000L, "indisunique", false, "indisprimary", false),
                    row("schemaname", "public", "tablename", "shipments", "indexrelname", "idx_shipments_old",
                            "idx_scan", 0L, "idx_tup_read", 0L, "idx_tup_fetch", 0L,
                            "index_bytes", 4_000L, "indisunique", false, "indisprimary", false)));
        }
        throw new SQLException("Unexpected SQL in test: " + sql);
    }

    private static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode node : array) {
            if (value.equals(node.get(field).asString())) {
                return node;
            }
        }
        throw new AssertionError("Not found: " + field + "=" + value);
    }

    @Test
    void reportsTableStatisticsDeadTupleRatioAndUnusedIndexes() throws Exception {
        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("filters").get("includeUnusedIndexes").asBoolean()).isTrue();
        assertThat(out.get("filters").has("tableFilter")).isFalse();
        JsonNode counts = out.get("counts");
        assertThat(counts.get("tablesLoaded").asInt()).isEqualTo(4);
        assertThat(counts.get("tablesMatched").asInt()).isEqualTo(4);
        assertThat(counts.get("tablesReturned").asInt()).isEqualTo(4);
        assertThat(counts.get("unusedIndexes").asInt()).isEqualTo(3);
        assertThat(counts.get("unusedIndexesReturned").asInt()).isEqualTo(3);
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.get("unusedIndexesTruncated").asBoolean()).isFalse();

        JsonNode orders = find(out.get("tables"), "table", "orders");
        assertThat(orders.get("schema").asString()).isEqualTo("public");
        assertThat(orders.get("seqScans").asLong()).isEqualTo(1000L);
        assertThat(orders.get("seqTuplesRead").asLong()).isEqualTo(50000L);
        assertThat(orders.get("indexScans").asLong()).isEqualTo(20L);
        assertThat(orders.get("indexTuplesFetched").asLong()).isEqualTo(30L);
        assertThat(orders.get("liveTuples").asLong()).isEqualTo(1000L);
        assertThat(orders.get("deadTuples").asLong()).isEqualTo(250L);
        assertThat(orders.get("deadTupleRatio").asDouble()).isEqualTo(0.2);
        assertThat(orders.get("modificationsSinceAnalyze").asLong()).isEqualTo(400L);
        assertThat(orders.get("totalBytes").asLong()).isEqualTo(1_000_000L);
        assertThat(orders.get("tableBytes").asLong()).isEqualTo(500_000L);
        assertThat(orders.get("indexBytes").asLong()).isEqualTo(500_000L);
        assertThat(orders.get("lastVacuum").asString()).isEqualTo("2026-12-29T10:00:00Z");
        assertThat(orders.get("lastAutovacuum").isNull()).isTrue();
        assertThat(orders.get("lastAnalyze").asString()).isEqualTo("2026-12-29T10:05:00Z");
        JsonNode shipments = find(out.get("tables"), "table", "shipments");
        assertThat(shipments.get("deadTupleRatio").asDouble()).isEqualTo(0.5);

        JsonNode unused = out.get("unusedIndexes");
        assertThat(unused.size()).isEqualTo(3);
        JsonNode status = find(unused, "index", "idx_orders_status");
        assertThat(status.get("table").asString()).isEqualTo("orders");
        assertThat(status.get("indexScans").asLong()).isZero();
        assertThat(status.get("indexBytes").asLong()).isEqualTo(10_000L);
        assertThat(status.get("unique").asBoolean()).isFalse();
        assertThat(status.get("primary").asBoolean()).isFalse();
        assertThat(status.get("constraintBacked").asBoolean()).isFalse();
        assertThat(status.get("droppable").asBoolean()).isTrue();
        JsonNode uniqueCode = find(unused, "index", "idx_orders_unique_code");
        assertThat(uniqueCode.get("unique").asBoolean()).isTrue();
        assertThat(uniqueCode.get("constraintBacked").asBoolean()).isTrue();
        assertThat(uniqueCode.get("droppable").asBoolean()).isFalse();

        verify(connection).setReadOnly(true);
        verify(connection).setAutoCommit(false);
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void filtersTablesAndUnusedIndexesCaseInsensitivelyWithoutConcatenatingSql() throws Exception {
        ObjectNode out = service.inspect("SHIP", null);

        assertThat(out.get("filters").get("tableFilter").asString()).isEqualTo("SHIP");
        JsonNode counts = out.get("counts");
        assertThat(counts.get("tablesLoaded").asInt()).isEqualTo(4);
        assertThat(counts.get("tablesMatched").asInt()).isEqualTo(1);
        assertThat(counts.get("unusedIndexes").asInt()).isEqualTo(1);
        assertThat(out.get("tables").size()).isEqualTo(1);
        assertThat(out.get("tables").get(0).get("table").asString()).isEqualTo("shipments");
        assertThat(out.get("unusedIndexes").size()).isEqualTo(1);
        assertThat(out.get("unusedIndexes").get(0).get("index").asString()).isEqualTo("idx_shipments_old");

        ArgumentCaptor<String> sqls = ArgumentCaptor.forClass(String.class);
        verify(connection, org.mockito.Mockito.times(2)).prepareStatement(sqls.capture());
        List<String> executed = new ArrayList<>(sqls.getAllValues());
        for (String sql : executed) {
            assertThat(sql).doesNotContain("SHIP").doesNotContain("ship").doesNotContain("tableFilter");
        }
    }

    @Test
    void matchesQualifiedSchemaTableNamesAndCountsUnusedEvenWhenListIsHidden() {
        ObjectNode qualified = service.inspect("public.", null);
        assertThat(qualified.get("counts").get("tablesMatched").asInt()).isEqualTo(3);
        assertThat(qualified.get("counts").get("unusedIndexes").asInt()).isEqualTo(3);

        ObjectNode hidden = service.inspect(null, false);
        assertThat(hidden.get("filters").get("includeUnusedIndexes").asBoolean()).isFalse();
        assertThat(hidden.get("counts").get("unusedIndexes").asInt()).isEqualTo(3);
        assertThat(hidden.get("counts").get("unusedIndexesReturned").asInt()).isZero();
        assertThat(hidden.get("unusedIndexesTruncated").asBoolean()).isFalse();
        assertThat(hidden.get("unusedIndexes").size()).isZero();

        ObjectNode none = service.inspect("does_not_exist", null);
        assertThat(none.get("counts").get("tablesMatched").asInt()).isZero();
        assertThat(none.get("tables").size()).isZero();
        assertThat(none.get("counts").get("unusedIndexes").asInt()).isZero();
    }

    @Test
    void rejectsTooLongFilterBeforeDatabaseInteraction() {
        ReadOnlyJdbcExecutor mockExecutor = mock(ReadOnlyJdbcExecutor.class);
        DbStatsService guarded = new DbStatsService(mockExecutor, jsonMapper);

        SpringLensException ex = catchThrowableOfType(
                () -> guarded.inspect("x".repeat(ToolArguments.MAX_FILTER_LENGTH + 1), null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("FILTER_TOO_LONG");
        org.mockito.Mockito.verify(mockExecutor, org.mockito.Mockito.never()).execute(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void capsTablesAtMaximumAndMarksTruncation() throws Exception {
        doAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("FROM pg_stat_user_indexes")) {
                return resultSet(List.of());
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            for (int i = 0; i < DbStatsService.MAX_TABLES + 5; i++) {
                rows.add(row("schemaname", "public", "relname", String.format("table_%03d", i)));
            }
            return resultSet(rows);
        }).when(statement).executeQuery();

        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("counts").get("tablesLoaded").asInt()).isEqualTo(DbStatsService.MAX_TABLES + 5);
        assertThat(out.get("counts").get("tablesReturned").asInt()).isEqualTo(DbStatsService.MAX_TABLES);
        assertThat(out.get("tables").size()).isEqualTo(DbStatsService.MAX_TABLES);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void capsUnusedIndexesAtMaximumWithExactCountersAndTruncationFlag() throws Exception {
        int total = DbStatsService.MAX_UNUSED_INDEXES + 5;
        doAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("FROM pg_stat_user_indexes")) {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (int i = 0; i < total; i++) {
                    rows.add(row("schemaname", "public", "tablename", "orders",
                            "indexrelname", String.format("idx_unused_%03d", i), "idx_scan", 0L,
                            "index_bytes", 1024L, "indisunique", false, "indisprimary", false));
                }
                return resultSet(rows);
            }
            return resultSet(List.of());
        }).when(statement).executeQuery();

        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("counts").get("unusedIndexes").asInt()).isEqualTo(total);
        assertThat(out.get("counts").get("unusedIndexesReturned").asInt())
                .isEqualTo(DbStatsService.MAX_UNUSED_INDEXES);
        assertThat(out.get("unusedIndexes").size()).isEqualTo(DbStatsService.MAX_UNUSED_INDEXES);
        assertThat(out.get("unusedIndexesTruncated").asBoolean()).isTrue();
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void masksSensitiveNamesAndHandlesNullStatistics() throws Exception {
        doAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("FROM pg_stat_user_indexes")) {
                return resultSet(List.of(row("schemaname", "public", "tablename", "users",
                        "indexrelname", "idx_users_token=abc123", "idx_scan", null,
                        "indisunique", false, "indisprimary", false)));
            }
            return resultSet(List.of(row("schemaname", "public", "relname", "users_token=abc123",
                    "seq_scan", null, "idx_scan", null, "n_live_tup", null, "n_dead_tup", null)));
        }).when(statement).executeQuery();

        ObjectNode out = service.inspect(null, null);

        JsonNode table = out.get("tables").get(0);
        assertThat(table.get("table").asString()).contains("***MASKED***").doesNotContain("abc123");
        assertThat(table.get("seqScans").isNull()).isTrue();
        assertThat(table.get("deadTupleRatio").asDouble()).isZero();
        // idx_scan null n'est pas considéré comme inutilisé.
        assertThat(out.get("counts").get("unusedIndexes").asInt()).isZero();
        assertThat(out.toString()).doesNotContain("abc123");
    }

    @Test
    void treatsNullTupleCountsAsZeroRatioAndComputesRatioFromCounts() throws Exception {
        doAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("FROM pg_stat_user_indexes")) {
                return resultSet(List.of(row("schemaname", "public", "tablename", "t",
                        "indexrelname", "i", "idx_scan", 0L, "indisunique", false, "indisprimary", false,
                        "index_bytes", 123L)));
            }
            return resultSet(List.of(row("schemaname", "public", "relname", "t",
                    "n_live_tup", 3L, "n_dead_tup", 1L)));
        }).when(statement).executeQuery();

        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("tables").get(0).get("deadTupleRatio").asDouble()).isEqualTo(0.25);
        JsonNode index = out.get("unusedIndexes").get(0);
        assertThat(index.get("indexTuplesRead").isNull()).isTrue();
        assertThat(index.get("indexBytes").asLong()).isEqualTo(123L);
    }
}
