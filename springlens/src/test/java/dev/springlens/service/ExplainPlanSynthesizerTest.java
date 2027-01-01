package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class ExplainPlanSynthesizerTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final ExplainPlanSynthesizer synthesizer = new ExplainPlanSynthesizer(jsonMapper);

    private static final String ANALYZED_PLAN = """
            [
              {
                "Plan": {
                  "Node Type": "Hash Join",
                  "Join Type": "Inner",
                  "Startup Cost": 1.09,
                  "Total Cost": 15.59,
                  "Plan Rows": 3,
                  "Plan Width": 12,
                  "Actual Startup Time": 0.123,
                  "Actual Total Time": 0.456,
                  "Actual Rows": 3,
                  "Actual Loops": 1,
                  "Shared Hit Blocks": 5,
                  "Shared Read Blocks": 2,
                  "Temp Written Blocks": 0,
                  "Plans": [
                    {
                      "Node Type": "Seq Scan",
                      "Relation Name": "orders",
                      "Alias": "o1_0",
                      "Startup Cost": 0.00,
                      "Total Cost": 1.03,
                      "Plan Rows": 3,
                      "Plan Width": 8,
                      "Actual Startup Time": 0.010,
                      "Actual Total Time": 0.020,
                      "Actual Rows": 3,
                      "Actual Loops": 1,
                      "Filter": "(o1_0.status = 'ACTIVE'::text)",
                      "Rows Removed by Filter": 2,
                      "Shared Hit Blocks": 1
                    },
                    {
                      "Node Type": "Index Scan",
                      "Relation Name": "order_items",
                      "Alias": "i1_0",
                      "Index Name": "idx_items_order_id",
                      "Startup Cost": 0.14,
                      "Total Cost": 14.10,
                      "Plan Rows": 2,
                      "Plan Width": 8,
                      "Actual Startup Time": 0.05,
                      "Actual Total Time": 0.30,
                      "Actual Rows": 10,
                      "Actual Loops": 3,
                      "Filter": "(i1_0.qty > 0)"
                    }
                  ]
                },
                "Planning Time": 0.123,
                "Execution Time": 0.789
              }
            ]
            """;

    private ObjectNode analyze(boolean analyze) {
        return synthesizer.synthesize(jsonMapper.readTree(ANALYZED_PLAN), analyze);
    }

    @Test
    void synthesizesAnalyzedPlanWithCostsTimingRowsScannedSeqScansAndBuffers() {
        ObjectNode out = analyze(true);

        assertThat(out.get("analyze").asBoolean()).isTrue();
        assertThat(out.get("planningTimeMs").asDouble()).isEqualTo(0.123);
        assertThat(out.get("executionTimeMs").asDouble()).isEqualTo(0.789);
        assertThat(out.get("estimatedCost").get("startup").asDouble()).isEqualTo(1.09);
        assertThat(out.get("estimatedCost").get("total").asDouble()).isEqualTo(15.59);
        assertThat(out.get("estimatedRows").asLong()).isEqualTo(3L);
        // Seq Scan: 3 rows * 1 loop; Index Scan: 10 rows * 3 loops. Hash Join is not a scan.
        assertThat(out.get("rowsScanned").asLong()).isEqualTo(33L);

        JsonNode seqScans = out.get("seqScans");
        assertThat(seqScans.size()).isEqualTo(1);
        JsonNode seq = seqScans.get(0);
        assertThat(seq.get("relation").asString()).isEqualTo("orders");
        assertThat(seq.get("alias").asString()).isEqualTo("o1_0");
        assertThat(seq.get("filter").asString()).isEqualTo("(o1_0.status = 'ACTIVE'::text)");
        assertThat(seq.get("planRows").asLong()).isEqualTo(3L);
        assertThat(seq.get("totalCost").asDouble()).isEqualTo(1.03);
        assertThat(seq.get("actualRows").asLong()).isEqualTo(3L);
        assertThat(seq.get("actualLoops").asLong()).isEqualTo(1L);
        assertThat(seq.get("actualTotalTime").asDouble()).isEqualTo(0.02);
        assertThat(seq.get("rowsRemovedByFilter").asLong()).isEqualTo(2L);

        JsonNode warnings = out.get("warnings");
        assertThat(warnings.size()).isEqualTo(1);
        assertThat(warnings.get(0).asString())
                .contains("Seq Scan on 'orders'")
                .contains("alias o1_0")
                .contains("read 3 rows")
                .contains("cost 1.03");

        JsonNode buffers = out.get("buffers");
        assertThat(buffers.get("sharedHit").asLong()).isEqualTo(5L);
        assertThat(buffers.get("sharedRead").asLong()).isEqualTo(2L);
        assertThat(buffers.get("tempWritten").asLong()).isZero();

        JsonNode nodes = out.get("nodes");
        assertThat(nodes.size()).isEqualTo(3);
        assertThat(nodes.get(0).get("nodeType").asString()).isEqualTo("Hash Join");
        assertThat(nodes.get(0).get("depth").asInt()).isZero();
        assertThat(nodes.get(0).has("actualRows")).isTrue();
        assertThat(nodes.get(1).get("nodeType").asString()).isEqualTo("Seq Scan");
        assertThat(nodes.get(1).get("depth").asInt()).isEqualTo(1);
        assertThat(nodes.get(1).get("relation").asString()).isEqualTo("orders");
        assertThat(nodes.get(2).get("indexName").asString()).isEqualTo("idx_items_order_id");
        assertThat(nodes.get(2).get("filter").asString()).isEqualTo("(i1_0.qty > 0)");
        assertThat(out.get("nodeCount").asLong()).isEqualTo(3L);
        assertThat(out.get("nodesTruncated").asBoolean()).isFalse();
        assertThat(out.get("seqScanCount").asLong()).isEqualTo(1L);
        assertThat(out.get("seqScansTruncated").asBoolean()).isFalse();
        assertThat(out.get("warningsTruncated").asBoolean()).isFalse();
    }

    @Test
    void estimateOnlyPlanHasNoExecutionMetricsOrBuffers() {
        JsonNode plan = jsonMapper.readTree("""
                [
                  {
                    "Plan": {
                      "Node Type": "Seq Scan",
                      "Relation Name": "orders",
                      "Startup Cost": 0,
                      "Total Cost": 5.5,
                      "Plan Rows": 120,
                      "Plan Width": 4
                    },
                    "Planning Time": 0.05
                  }
                ]
                """);

        ObjectNode out = synthesizer.synthesize(plan, false);

        assertThat(out.get("analyze").asBoolean()).isFalse();
        assertThat(out.get("planningTimeMs").asDouble()).isEqualTo(0.05);
        assertThat(out.has("executionTimeMs")).isFalse();
        assertThat(out.has("rowsScanned")).isFalse();
        assertThat(out.has("buffers")).isFalse();
        assertThat(out.has("actualRows")).isFalse();
        assertThat(out.get("seqScans").get(0).has("actualRows")).isFalse();
        assertThat(out.get("warnings").get(0).asString()).contains("is estimated to read 120 rows");
        assertThat(out.get("nodes").get(0).has("actualRows")).isFalse();
    }

    @Test
    void analyzeRequestedButNoExecutionTimeTreatedAsEstimateOnly() {
        JsonNode plan = jsonMapper.readTree("""
                {"Plan": {"Node Type": "Result", "Total Cost": 0.01, "Plan Rows": 1}}
                """);

        ObjectNode out = synthesizer.synthesize(plan, true);

        assertThat(out.get("analyze").asBoolean()).isTrue();
        assertThat(out.has("executionTimeMs")).isFalse();
        assertThat(out.has("rowsScanned")).isFalse();
        assertThat(out.get("nodeCount").asLong()).isEqualTo(1L);
    }

    @Test
    void capsFlattenedNodesButStillCountsAllSeqScans() {
        StringBuilder json = new StringBuilder("{\"Plan\":{\"Node Type\":\"Append\",\"Plans\":[");
        int children = 120;
        for (int i = 0; i < children; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"Node Type\":\"Seq Scan\",\"Relation Name\":\"t").append(i)
                    .append("\",\"Plan Rows\":").append(i + 1).append("}");
        }
        json.append("]}}");

        ObjectNode out = synthesizer.synthesize(jsonMapper.readTree(json.toString()), false);

        assertThat(out.get("nodeCount").asLong()).isEqualTo(children + 1L);
        assertThat(out.get("nodes").size()).isEqualTo(ExplainPlanSynthesizer.MAX_NODES);
        assertThat(out.get("nodesTruncated").asBoolean()).isTrue();
        assertThat(out.get("seqScans").size()).isEqualTo(ExplainPlanSynthesizer.MAX_SEQ_SCANS);
        assertThat(out.get("seqScansTruncated").asBoolean()).isTrue();
        assertThat(out.get("seqScanCount").asLong()).isEqualTo(children);
        assertThat(out.get("warnings").size()).isEqualTo(ExplainPlanSynthesizer.MAX_WARNINGS);
        assertThat(out.get("warningsTruncated").asBoolean()).isTrue();
    }

    @Test
    void truncatesLongFilters() {
        String longFilter = "(description = '" + "x".repeat(600) + "')";
        ObjectNode plan = jsonMapper.createObjectNode();
        ObjectNode top = plan.putObject("Plan");
        top.put("Node Type", "Seq Scan");
        top.put("Relation Name", "docs");
        top.put("Filter", longFilter);

        ObjectNode out = synthesizer.synthesize(jsonMapper.createArrayNode().add(plan), false);

        assertThat(out.get("seqScans").get(0).get("filter").asString()).hasSize(403).endsWith("...");
        assertThat(out.get("nodes").get(0).get("filter").asString()).hasSize(403).endsWith("...");
    }

    @Test
    void rejectsMissingEmptyOrUnexpectedExplainOutput() {
        for (JsonNode bad : new JsonNode[] { null, jsonMapper.nullNode(), jsonMapper.readTree("[]"),
                jsonMapper.readTree("{}"), jsonMapper.readTree("[{}]"), jsonMapper.readTree("\"text\""),
                jsonMapper.readTree("[{\"Plan\": \"not-an-object\"}]") }) {
            SpringLensException ex = catchThrowableOfType(
                    () -> synthesizer.synthesize(bad, true), SpringLensException.class);
            assertThat(ex).as("input %s", bad).isNotNull();
            assertThat(ex.getCode()).as("input %s", bad).isEqualTo("INVALID_EXPLAIN_OUTPUT");
        }
    }
}
