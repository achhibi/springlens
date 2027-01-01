package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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

import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.ReadOnlyJdbcExecutor.ConnectionFactory;
import dev.springlens.service.schema.SchemaRenderer;
import dev.springlens.service.schema.SchemaSnapshot;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DbSchemaServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private DbSchemaService service;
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
        when(statement.executeQuery()).thenAnswer(invocation -> resultSetFor(lastSql));
        ReadOnlyJdbcExecutor executor = new ReadOnlyJdbcExecutor(properties, new LocalhostGuard(), connectionFactory);
        service = new DbSchemaService(executor, jsonMapper);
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
        when(rs.getBoolean(anyString())).thenAnswer(invocation -> {
            Object value = rows.get(index[0]).get(invocation.getArgument(0, String.class));
            return Boolean.TRUE.equals(value);
        });
        when(rs.getObject(anyString())).thenAnswer(invocation -> rows.get(index[0]).get(invocation.getArgument(0, String.class)));
        return rs;
    }

    private static ResultSet resultSetFor(String sql) throws SQLException {
        if (sql.contains("information_schema.columns")) {
            return resultSet(List.of(
                    row("table_schema", "public", "table_name", "orders", "column_name", "id",
                            "data_type", "bigint", "udt_name", "int8", "character_maximum_length", null,
                            "numeric_precision", null, "numeric_scale", null, "is_nullable", "NO",
                            "column_default", "nextval('orders_id_seq'::regclass)"),
                    row("table_schema", "public", "table_name", "orders", "column_name", "status",
                            "data_type", "character varying", "udt_name", "varchar", "character_maximum_length", 20,
                            "numeric_precision", null, "numeric_scale", null, "is_nullable", "NO",
                            "column_default", "'NEW'::character varying"),
                    row("table_schema", "public", "table_name", "orders", "column_name", "created_at",
                            "data_type", "timestamp with time zone", "udt_name", "timestamptz",
                            "character_maximum_length", null, "numeric_precision", null, "numeric_scale", null,
                            "is_nullable", "NO", "column_default", "now()"),
                    row("table_schema", "public", "table_name", "orders", "column_name", "total",
                            "data_type", "numeric", "udt_name", "numeric", "character_maximum_length", null,
                            "numeric_precision", 10, "numeric_scale", 2, "is_nullable", "YES", "column_default", null),
                    row("table_schema", "public", "table_name", "order_items", "column_name", "id",
                            "data_type", "bigint", "udt_name", "int8", "character_maximum_length", null,
                            "numeric_precision", null, "numeric_scale", null, "is_nullable", "NO", "column_default", null),
                    row("table_schema", "public", "table_name", "order_items", "column_name", "order_id",
                            "data_type", "bigint", "udt_name", "int8", "character_maximum_length", null,
                            "numeric_precision", null, "numeric_scale", null, "is_nullable", "NO", "column_default", null),
                    row("table_schema", "public", "table_name", "order_items", "column_name", "note",
                            "data_type", "text", "udt_name", "text", "character_maximum_length", null,
                            "numeric_precision", null, "numeric_scale", null, "is_nullable", "YES", "column_default", null),
                    row("table_schema", "public", "table_name", "shipments", "column_name", "id",
                            "data_type", "bigint", "udt_name", "int8", "character_maximum_length", null,
                            "numeric_precision", null, "numeric_scale", null, "is_nullable", "NO", "column_default", null),
                    row("table_schema", "public", "table_name", "shipments", "column_name", "order_id",
                            "data_type", "bigint", "udt_name", "int8", "character_maximum_length", null,
                            "numeric_precision", null, "numeric_scale", null, "is_nullable", "NO", "column_default", null),
                    row("table_schema", "public", "table_name", "shipments", "column_name", "deleted_at",
                            "data_type", "timestamp without time zone", "udt_name", "timestamp",
                            "character_maximum_length", null, "numeric_precision", null, "numeric_scale", null,
                            "is_nullable", "YES", "column_default", null)));
        }
        if (sql.contains("PRIMARY KEY")) {
            return resultSet(List.of(
                    row("table_schema", "public", "table_name", "orders", "column_name", "id", "ordinal_position", 1),
                    row("table_schema", "public", "table_name", "order_items", "column_name", "id", "ordinal_position", 1),
                    row("table_schema", "public", "table_name", "shipments", "column_name", "id", "ordinal_position", 1)));
        }
        if (sql.contains("FROM pg_constraint")) {
            return resultSet(List.of(
                    row("table_schema", "public", "table_name", "order_items", "constraint_name", "fk_order_items_order",
                            "column_name", "order_id", "ordinal_position", 1, "target_schema", "public",
                            "target_table", "orders", "target_column", "id"),
                    row("table_schema", "public", "table_name", "shipments", "constraint_name", "fk_shipments_order",
                            "column_name", "order_id", "ordinal_position", 1, "target_schema", "public",
                            "target_table", "orders", "target_column", "id")));
        }
        if (sql.contains("FROM pg_indexes")) {
            return resultSet(List.of(
                    row("schemaname", "public", "tablename", "orders", "indexname", "orders_pkey",
                            "indexdef", "CREATE UNIQUE INDEX orders_pkey ON public.orders USING btree (id)"),
                    row("schemaname", "public", "tablename", "orders", "indexname", "idx_orders_status",
                            "indexdef", "CREATE INDEX idx_orders_status ON public.orders USING btree (status)"),
                    row("schemaname", "public", "tablename", "order_items", "indexname", "idx_order_items_order_id",
                            "indexdef", "CREATE INDEX idx_order_items_order_id ON public.order_items USING btree (order_id)"),
                    row("schemaname", "public", "tablename", "order_items", "indexname", "idx_order_items_note",
                            "indexdef", "CREATE INDEX idx_order_items_note ON public.order_items USING btree (lower(note))"),
                    row("schemaname", "public", "tablename", "shipments", "indexname", "idx_shipments_order_partial",
                            "indexdef", "CREATE INDEX idx_shipments_order_partial ON public.shipments USING btree (order_id) WHERE (deleted_at IS NULL)")));
        }
        if (sql.contains("FROM pg_index")) {
            return resultSet(List.of(
                    row("schemaname", "public", "tablename", "orders", "indexname", "orders_pkey",
                            "indisunique", true, "indisvalid", true),
                    row("schemaname", "public", "tablename", "orders", "indexname", "idx_orders_status",
                            "indisunique", false, "indisvalid", false),
                    row("schemaname", "public", "tablename", "order_items", "indexname", "idx_order_items_order_id",
                            "indisunique", false, "indisvalid", true),
                    row("schemaname", "public", "tablename", "order_items", "indexname", "idx_order_items_note",
                            "indisunique", false, "indisvalid", true),
                    row("schemaname", "public", "tablename", "shipments", "indexname", "idx_shipments_order_partial",
                            "indisunique", false, "indisvalid", true)));
        }
        throw new SQLException("Unexpected SQL in test: " + sql);
    }

    private static JsonNode table(ObjectNode result, String name) {
        for (JsonNode table : result.get("tables")) {
            if (table.get("table").asString().equals(name)) {
                return table;
            }
        }
        throw new AssertionError("Table not found: " + name);
    }

    private static JsonNode column(JsonNode table, String name) {
        for (JsonNode column : table.get("columns")) {
            if (column.get("name").asString().equals(name)) {
                return column;
            }
        }
        throw new AssertionError("Column not found: " + name);
    }

    @Test
    void reportsTablesColumnsPrimaryKeysForeignKeysIndexesAndMissingFkIndexWarnings() throws Exception {
        ObjectNode out = service.inspect(null);

        JsonNode counts = out.get("counts");
        assertThat(counts.get("tablesTotal").asInt()).isEqualTo(3);
        assertThat(counts.get("tablesMatched").asInt()).isEqualTo(3);
        assertThat(counts.get("tablesReturned").asInt()).isEqualTo(3);
        assertThat(counts.get("foreignKeys").asInt()).isEqualTo(2);
        assertThat(counts.get("foreignKeysWithoutIndex").asInt()).isEqualTo(1);
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.has("tableFilter")).isFalse();

        JsonNode tables = out.get("tables");
        assertThat(tables.size()).isEqualTo(3);
        assertThat(tables.get(0).get("table").asString()).isEqualTo("order_items");
        assertThat(tables.get(1).get("table").asString()).isEqualTo("orders");
        assertThat(tables.get(2).get("table").asString()).isEqualTo("shipments");

        JsonNode orders = table(out, "orders");
        assertThat(orders.get("schema").asString()).isEqualTo("public");
        JsonNode id = column(orders, "id");
        assertThat(id.get("type").asString()).isEqualTo("bigint");
        assertThat(id.get("nullable").asBoolean()).isFalse();
        assertThat(id.get("primaryKey").asBoolean()).isTrue();
        assertThat(id.get("default").asString()).contains("nextval");
        assertThat(column(orders, "status").get("type").asString()).isEqualTo("varchar(20)");
        assertThat(column(orders, "status").get("primaryKey").asBoolean()).isFalse();
        assertThat(column(orders, "created_at").get("type").asString()).isEqualTo("timestamptz");
        JsonNode total = column(orders, "total");
        assertThat(total.get("type").asString()).isEqualTo("numeric(10,2)");
        assertThat(total.get("nullable").asBoolean()).isTrue();
        assertThat(total.has("default")).isFalse();
        assertThat(orders.get("foreignKeys").size()).isZero();
        JsonNode orderIndexes = orders.get("indexes");
        assertThat(orderIndexes.size()).isEqualTo(2);
        assertThat(orderIndexes.get(0).get("name").asString()).isEqualTo("idx_orders_status");
        assertThat(orderIndexes.get(0).get("valid").asBoolean()).isFalse();
        assertThat(orderIndexes.get(0).get("columns").get(0).asString()).isEqualTo("status");
        assertThat(orderIndexes.get(1).get("name").asString()).isEqualTo("orders_pkey");
        assertThat(orderIndexes.get(1).get("unique").asBoolean()).isTrue();
        assertThat(orderIndexes.get(1).get("valid").asBoolean()).isTrue();

        JsonNode items = table(out, "order_items");
        assertThat(column(items, "note").get("type").asString()).isEqualTo("text");
        JsonNode itemsFk = items.get("foreignKeys").get(0);
        assertThat(itemsFk.get("name").asString()).isEqualTo("fk_order_items_order");
        assertThat(itemsFk.get("columns").get(0).asString()).isEqualTo("order_id");
        assertThat(itemsFk.get("references").get("schema").asString()).isEqualTo("public");
        assertThat(itemsFk.get("references").get("table").asString()).isEqualTo("orders");
        assertThat(itemsFk.get("references").get("columns").get(0).asString()).isEqualTo("id");
        assertThat(itemsFk.get("hasSupportingIndex").asBoolean()).isTrue();
        JsonNode itemIndexes = items.get("indexes");
        assertThat(itemIndexes.size()).isEqualTo(2);
        assertThat(itemIndexes.get(0).get("name").asString()).isEqualTo("idx_order_items_note");
        assertThat(itemIndexes.get(0).get("expression").asBoolean()).isTrue();
        assertThat(itemIndexes.get(0).get("columns").size()).isZero();
        assertThat(itemIndexes.get(1).get("name").asString()).isEqualTo("idx_order_items_order_id");
        assertThat(itemIndexes.get(1).get("columns").get(0).asString()).isEqualTo("order_id");
        assertThat(itemIndexes.get(1).get("expression").asBoolean()).isFalse();

        JsonNode shipments = table(out, "shipments");
        assertThat(column(shipments, "deleted_at").get("type").asString()).isEqualTo("timestamp");
        JsonNode shipmentsFk = shipments.get("foreignKeys").get(0);
        assertThat(shipmentsFk.get("hasSupportingIndex").asBoolean()).isFalse();
        JsonNode shipmentsIndexes = shipments.get("indexes");
        assertThat(shipmentsIndexes.get(0).get("name").asString()).isEqualTo("idx_shipments_order_partial");
        assertThat(shipmentsIndexes.get(0).get("partial").asBoolean()).isTrue();
        assertThat(shipmentsIndexes.get(0).get("columns").get(0).asString()).isEqualTo("order_id");

        JsonNode warnings = out.get("foreignKeyWarnings");
        assertThat(warnings.size()).isEqualTo(1);
        JsonNode warning = warnings.get(0);
        assertThat(warning.get("code").asString()).isEqualTo("MISSING_FK_INDEX");
        assertThat(warning.get("schema").asString()).isEqualTo("public");
        assertThat(warning.get("table").asString()).isEqualTo("shipments");
        assertThat(warning.get("constraint").asString()).isEqualTo("fk_shipments_order");
        assertThat(warning.get("columns").get(0).asString()).isEqualTo("order_id");
        assertThat(warning.get("message").asString())
                .contains("fk_shipments_order")
                .contains("public.shipments")
                .contains("(order_id)");

        verify(connection).setReadOnly(true);
        verify(connection).setAutoCommit(false);
        verify(connection).rollback();
        verify(connection).close();
    }

    @Test
    void tableFilterOnlyRestrictsTablesWhileWarningsStillCoverAllTables() {
        ObjectNode out = service.inspect("SHIP");

        assertThat(out.get("tableFilter").asString()).isEqualTo("SHIP");
        assertThat(out.get("counts").get("tablesTotal").asInt()).isEqualTo(3);
        assertThat(out.get("counts").get("tablesMatched").asInt()).isEqualTo(1);
        assertThat(out.get("counts").get("tablesReturned").asInt()).isEqualTo(1);
        assertThat(out.get("counts").get("foreignKeys").asInt()).isEqualTo(2);
        assertThat(out.get("counts").get("foreignKeysWithoutIndex").asInt()).isEqualTo(1);
        assertThat(out.get("tables").size()).isEqualTo(1);
        assertThat(out.get("tables").get(0).get("table").asString()).isEqualTo("shipments");
        assertThat(out.get("foreignKeyWarnings").size()).isEqualTo(1);
        assertThat(out.get("foreignKeyWarnings").get(0).get("table").asString()).isEqualTo("shipments");

        ObjectNode byQualifiedName = service.inspect("public.ord");
        assertThat(byQualifiedName.get("counts").get("tablesMatched").asInt()).isEqualTo(2);
        assertThat(byQualifiedName.get("foreignKeyWarnings").size()).isEqualTo(1);

        ObjectNode none = service.inspect("no_such_table");
        assertThat(none.get("counts").get("tablesMatched").asInt()).isZero();
        assertThat(none.get("tables").size()).isZero();
        assertThat(none.get("foreignKeyWarnings").size()).isEqualTo(1);
    }

    @Test
    void repeatedInspectionsWithinTheTtlReuseTheCachedSnapshot() throws Exception {
        service.inspect(null);
        service.inspect("orders");
        service.inspect(null);

        // Five catalogue queries for the first load only.
        verify(connection, org.mockito.Mockito.times(5)).prepareStatement(anyString());
    }

    @Test
    void cacheExpiresAfterTheTtlAndCanBeBypassedOrInvalidated() throws Exception {
        SpringLensProperties properties = new SpringLensProperties();
        properties.setDbUrl("jdbc:postgresql://localhost:5432/app");
        ConnectionFactory factory = mock(ConnectionFactory.class);
        when(factory.open(anyString(), anyString(), anyString())).thenReturn(connection);
        ReadOnlyJdbcExecutor executor = new ReadOnlyJdbcExecutor(properties, new LocalhostGuard(), factory);
        long[] now = { 0L };
        dev.springlens.service.schema.SchemaSnapshotLoader loader = new dev.springlens.service.schema.SchemaSnapshotLoader(
                new dev.springlens.service.dialect.PostgresDialect(), () -> now[0], 30_000_000_000L);

        loader.loadCached(executor);
        now[0] = 29_000_000_000L;
        loader.loadCached(executor);
        verify(factory, org.mockito.Mockito.times(1)).open(anyString(), anyString(), anyString());

        now[0] = 31_000_000_000L;
        loader.loadCached(executor);
        verify(factory, org.mockito.Mockito.times(2)).open(anyString(), anyString(), anyString());

        loader.loadCached(executor, true);
        verify(factory, org.mockito.Mockito.times(3)).open(anyString(), anyString(), anyString());

        loader.invalidateCache();
        loader.loadCached(executor);
        verify(factory, org.mockito.Mockito.times(4)).open(anyString(), anyString(), anyString());
    }

    @Test
    void tableFilterIsNeverConcatenatedIntoExecutedSql() throws Exception {
        String hostile = "x'; DROP TABLE orders; --";
        ObjectNode out = service.inspect(hostile);

        assertThat(out.get("counts").get("tablesMatched").asInt()).isZero();
        ArgumentCaptor<String> sqls = ArgumentCaptor.forClass(String.class);
        verify(connection, atLeastOnce()).prepareStatement(sqls.capture());
        List<String> executed = new ArrayList<>(sqls.getAllValues());
        assertThat(executed).hasSize(5);
        for (String sql : executed) {
            assertThat(sql).doesNotContain(hostile).doesNotContain("DROP TABLE").doesNotContain("ship");
        }
        assertThat(executed).anyMatch(sql -> sql.contains("FROM pg_constraint con")
                && sql.contains("unnest(con.conkey, con.confkey)")
                && !sql.contains("constraint_column_usage"));
        verify(connection).rollback();
        verify(connection).close();
    }

    private void stubSchemaRows(List<Map<String, Object>> columns, List<Map<String, Object>> primaryKeys,
            List<Map<String, Object>> foreignKeys, List<Map<String, Object>> indexes,
            List<Map<String, Object>> indexFlags) throws Exception {
        doAnswer(invocation -> {
            String sql = lastSql;
            if (sql.contains("information_schema.columns")) {
                return resultSet(columns);
            }
            if (sql.contains("PRIMARY KEY")) {
                return resultSet(primaryKeys);
            }
            if (sql.contains("FROM pg_constraint")) {
                return resultSet(foreignKeys);
            }
            if (sql.contains("FROM pg_indexes")) {
                return resultSet(indexes);
            }
            if (sql.contains("FROM pg_index")) {
                return resultSet(indexFlags);
            }
            throw new SQLException("Unexpected SQL in test: " + sql);
        }).when(statement).executeQuery();
    }

    @Test
    void preservesCompositeForeignKeyColumnAndTargetColumnOrder() throws Exception {
        stubSchemaRows(
                List.of(
                        row("table_schema", "public", "table_name", "child", "column_name", "a",
                                "data_type", "bigint", "udt_name", "int8"),
                        row("table_schema", "public", "table_name", "child", "column_name", "b",
                                "data_type", "bigint", "udt_name", "int8"),
                        row("table_schema", "public", "table_name", "parent", "column_name", "x",
                                "data_type", "bigint", "udt_name", "int8"),
                        row("table_schema", "public", "table_name", "parent", "column_name", "y",
                                "data_type", "bigint", "udt_name", "int8")),
                List.of(),
                List.of(
                        row("table_schema", "public", "table_name", "child", "constraint_name", "fk_child_parent",
                                "column_name", "a", "ordinal_position", 1, "target_schema", "public",
                                "target_table", "parent", "target_column", "y"),
                        row("table_schema", "public", "table_name", "child", "constraint_name", "fk_child_parent",
                                "column_name", "b", "ordinal_position", 2, "target_schema", "public",
                                "target_table", "parent", "target_column", "x")),
                List.of(row("schemaname", "public", "tablename", "child", "indexname", "idx_child_ab",
                        "indexdef", "CREATE INDEX idx_child_ab ON public.child USING btree (a, b)")),
                List.of(row("schemaname", "public", "tablename", "child", "indexname", "idx_child_ab",
                        "indisunique", false, "indisvalid", true)));

        ObjectNode out = service.inspect(null);

        JsonNode fk = table(out, "child").get("foreignKeys").get(0);
        assertThat(fk.get("columns").get(0).asString()).isEqualTo("a");
        assertThat(fk.get("columns").get(1).asString()).isEqualTo("b");
        assertThat(fk.get("references").get("table").asString()).isEqualTo("parent");
        // Les colonnes cibles suivent l'ordinalité (y puis x), pas un tri alphabétique.
        assertThat(fk.get("references").get("columns").get(0).asString()).isEqualTo("y");
        assertThat(fk.get("references").get("columns").get(1).asString()).isEqualTo("x");
        assertThat(fk.get("hasSupportingIndex").asBoolean()).isTrue();
    }

    @Test
    void keepsHomonymousForeignKeyConstraintsOnDifferentTablesDistinct() throws Exception {
        stubSchemaRows(
                List.of(
                        row("table_schema", "public", "table_name", "alpha", "column_name", "ref",
                                "data_type", "bigint", "udt_name", "int8"),
                        row("table_schema", "public", "table_name", "beta", "column_name", "ref",
                                "data_type", "bigint", "udt_name", "int8"),
                        row("table_schema", "public", "table_name", "parent_a", "column_name", "id",
                                "data_type", "bigint", "udt_name", "int8"),
                        row("table_schema", "public", "table_name", "parent_b", "column_name", "code",
                                "data_type", "text", "udt_name", "text")),
                List.of(),
                List.of(
                        row("table_schema", "public", "table_name", "alpha", "constraint_name", "fk_shared",
                                "column_name", "ref", "ordinal_position", 1, "target_schema", "public",
                                "target_table", "parent_a", "target_column", "id"),
                        row("table_schema", "public", "table_name", "beta", "constraint_name", "fk_shared",
                                "column_name", "ref", "ordinal_position", 1, "target_schema", "public",
                                "target_table", "parent_b", "target_column", "code")),
                List.of(),
                List.of());

        ObjectNode out = service.inspect(null);

        JsonNode alphaFk = table(out, "alpha").get("foreignKeys").get(0);
        assertThat(alphaFk.get("name").asString()).isEqualTo("fk_shared");
        assertThat(alphaFk.get("references").get("table").asString()).isEqualTo("parent_a");
        assertThat(alphaFk.get("references").get("columns").get(0).asString()).isEqualTo("id");
        JsonNode betaFk = table(out, "beta").get("foreignKeys").get(0);
        assertThat(betaFk.get("name").asString()).isEqualTo("fk_shared");
        assertThat(betaFk.get("references").get("table").asString()).isEqualTo("parent_b");
        assertThat(betaFk.get("references").get("columns").get(0).asString()).isEqualTo("code");
    }

    @Test
    void capsForeignKeyWarningsAtMaximumWithExactCountAndTruncationFlag() {
        int total = SchemaRenderer.MAX_FK_WARNINGS + 5;
        List<SchemaSnapshot.ForeignKey> fks = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            fks.add(new SchemaSnapshot.ForeignKey(String.format("fk_%03d", i), List.of("parent_id"),
                    "public", "parent", List.of("id"), false));
        }
        SchemaSnapshot snapshot = new SchemaSnapshot(List.of(new SchemaSnapshot.Table("public", "child",
                List.of(new SchemaSnapshot.Column("parent_id", "bigint", false, null, false)), List.of(), fks)));

        ObjectNode out = new SchemaRenderer(jsonMapper).render(snapshot, null);

        assertThat(out.get("counts").get("foreignKeys").asInt()).isEqualTo(total);
        assertThat(out.get("counts").get("foreignKeysWithoutIndex").asInt()).isEqualTo(total);
        assertThat(out.get("foreignKeyWarnings").size()).isEqualTo(SchemaRenderer.MAX_FK_WARNINGS);
        assertThat(out.get("foreignKeyWarningsTruncated").asBoolean()).isTrue();
    }
}
