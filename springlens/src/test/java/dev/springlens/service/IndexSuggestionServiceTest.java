package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import dev.springlens.service.ReadOnlyJdbcExecutor;
import dev.springlens.service.ReadOnlyJdbcExecutor.SqlWork;
import dev.springlens.service.schema.SchemaSnapshot;
import dev.springlens.service.schema.SchemaSnapshot.Table;
import dev.springlens.service.schema.SchemaSnapshotLoader;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class IndexSuggestionServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private SqlExplainService sqlExplainService;
    private ReadOnlyJdbcExecutor jdbcExecutor;
    private SchemaSnapshotLoader schemaSnapshotLoader;
    private IndexSuggestionService service;

    @BeforeEach
    void setUp() {
        sqlExplainService = mock(SqlExplainService.class);
        jdbcExecutor = mock(ReadOnlyJdbcExecutor.class);
        schemaSnapshotLoader = mock(SchemaSnapshotLoader.class);
        service = new IndexSuggestionService(sqlExplainService, jdbcExecutor, schemaSnapshotLoader, jsonMapper);
    }

    private Table ordersTable(SchemaSnapshot.Index... indexes) {
        return new Table("public", "orders", List.of(
                new SchemaSnapshot.Column("id", "integer", true, null, false),
                new SchemaSnapshot.Column("status", "varchar(20)", true, null, false)), List.of(indexes), List.of());
    }

    private SchemaSnapshot.Index idIndex() {
        return new SchemaSnapshot.Index("idx_orders_id", "CREATE INDEX idx_orders_id ON public.orders USING btree (id)", false, true);
    }

    private void stubExecutorWithSnapshot(SchemaSnapshot snapshot) throws Exception {
        when(jdbcExecutor.execute(any(SqlWork.class))).thenAnswer(invocation -> {
            SqlWork<?> work = invocation.getArgument(0);
            try {
                return work.apply(mock(Connection.class));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        when(schemaSnapshotLoader.load(any(Connection.class))).thenReturn(snapshot);
    }

    private ObjectNode planWithSeqScan(String relation, String filter, double planRows) {
        ObjectNode plan = jsonMapper.createObjectNode();
        plan.put("sql", "select * from orders where x");
        ArrayNode seqScans = plan.putArray("seqScans");
        ObjectNode scan = seqScans.addObject();
        scan.put("relation", relation);
        scan.put("filter", filter);
        scan.put("planRows", planRows);
        return plan;
    }

    @Test
    void suggestsIndexColumnsDerivedFromSeqScanFilter() throws Exception {
        when(sqlExplainService.explain(anyString(), any())).thenReturn(planWithSeqScan("orders",
                "status = 'PAID' and id > 5", 1000.0));
        stubExecutorWithSnapshot(new SchemaSnapshot(List.of(ordersTable())));

        ObjectNode out = service.suggest("select * from orders where status = 'PAID' and id > 5", false);

        assertThat(out.get("analyze").asBoolean()).isFalse();
        assertThat(out.get("ddlExecuted").asBoolean()).isFalse();
        assertThat(out.get("seqScansAnalyzed").asInt()).isEqualTo(1);
        JsonNode suggestions = out.get("suggestions");
        assertThat(suggestions.size()).isEqualTo(1);
        ObjectNode suggestion = (ObjectNode) suggestions.get(0);
        assertThat(suggestion.get("schema").asString()).isEqualTo("public");
        assertThat(suggestion.get("table").asString()).isEqualTo("orders");
        assertThat(suggestion.get("columns").get(0).asString()).isEqualTo("status");
        assertThat(suggestion.get("columns").get(1).asString()).isEqualTo("id");
        assertThat(suggestion.get("reason").asString()).contains("status").contains("id");
        assertThat(suggestion.get("planRows").asDouble()).isEqualTo(1000.0);
        assertThat(suggestion.get("confidence").asString()).isEqualTo("medium");
        assertThat(out.has("message")).isFalse();
    }

    @Test
    void omitsSuggestionWhenLeadingColumnsAreAlreadyCoveredByAnIndex() throws Exception {
        when(sqlExplainService.explain(anyString(), any())).thenReturn(planWithSeqScan("orders", "id > 5", 10.0));
        stubExecutorWithSnapshot(new SchemaSnapshot(List.of(ordersTable(idIndex()))));

        ObjectNode out = service.suggest("select * from orders where id > 5", null);

        assertThat(out.get("suggestionsCount").asInt()).isZero();
        assertThat(out.get("seqScansAnalyzed").asInt()).isZero();
        assertThat(out.has("message")).isTrue();
        assertThat(out.get("message").asString()).contains("No index suggestion");
    }

    @Test
    void omitsMultiColumnSuggestionWhenLeadingColumnsMatchAnExistingIndexIgnoringCase() throws Exception {
        SchemaSnapshot.Index upperIndex = new SchemaSnapshot.Index("idx_orders_status_id",
                "CREATE INDEX idx_orders_status_id ON public.orders USING btree (\"STATUS\", \"ID\")",
                false, true);
        when(sqlExplainService.explain(anyString(), any())).thenReturn(planWithSeqScan("orders",
                "status = 'PAID' and id > 5", 1000.0));
        stubExecutorWithSnapshot(new SchemaSnapshot(List.of(ordersTable(upperIndex))));

        ObjectNode out = service.suggest("select * from orders where status = 'PAID' and id > 5", false);

        assertThat(out.get("suggestionsCount").asInt()).isZero();
        assertThat(out.get("seqScansAnalyzed").asInt()).isZero();
    }

    @Test
    void exposesExactSeqScanCountAndTruncationFlagsInPlanSummary() throws Exception {
        ObjectNode plan = planWithSeqScan("orders", "status = 'PAID'", 10.0);
        plan.put("seqScanCount", 150);
        plan.put("seqScansTruncated", true);
        plan.put("warningsTruncated", true);
        when(sqlExplainService.explain(anyString(), any())).thenReturn(plan);
        stubExecutorWithSnapshot(new SchemaSnapshot(List.of(ordersTable())));

        ObjectNode out = service.suggest("select * from orders where status = 'PAID'", false);

        JsonNode summary = out.get("plan");
        assertThat(summary.get("seqScanCount").asLong()).isEqualTo(150L);
        assertThat(summary.get("seqScansTruncated").asBoolean()).isTrue();
        assertThat(summary.get("warningsTruncated").asBoolean()).isTrue();
    }

    @Test
    void marksAmbiguousRelationNamesAsHeuristics() throws Exception {
        Table otherOrders = new Table("analytics", "orders", List.of(
                new SchemaSnapshot.Column("id", "integer", true, null, false)), List.of(), List.of());
        when(sqlExplainService.explain(anyString(), any())).thenReturn(planWithSeqScan("orders", "id > 5", 10.0));
        stubExecutorWithSnapshot(new SchemaSnapshot(List.of(ordersTable(idIndex()), otherOrders)));

        ObjectNode out = service.suggest("select * from orders where id > 5", null);

        assertThat(out.get("suggestionsCount").asInt()).isZero();
        assertThat(out.get("hypotheses").size()).isGreaterThanOrEqualTo(1);
        assertThat(out.toString()).contains("Ambiguous relation name(s)");
    }

    @Test
    void propagatesExplainFailureWithoutLoadingTheSchema() {
        when(sqlExplainService.explain(anyString(), any()))
                .thenThrow(new SpringLensException("INVALID_SQL", "not a SELECT"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.suggest("update orders set status = 'PAID'", false), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("INVALID_SQL");
    }

    @Test
    void usesAnalyzeFlagFromParameter() throws Exception {
        when(sqlExplainService.explain(anyString(), any())).thenReturn(planWithSeqScan("orders", "id > 5", 10.0));
        stubExecutorWithSnapshot(new SchemaSnapshot(List.of(ordersTable())));

        ObjectNode out = service.suggest("select * from orders where id > 5", true);

        assertThat(out.get("analyze").asBoolean()).isTrue();
    }
}
