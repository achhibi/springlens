package dev.springlens.json;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import dev.springlens.config.JsonConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

class JsonNodesTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void readersTolerateNullMissingAndNullNodes() {
        for (JsonNode absent : new JsonNode[] { null, NullNode.getInstance(), MissingNode.getInstance() }) {
            assertThat(JsonNodes.textOrNull(absent)).isNull();
            assertThat(JsonNodes.scalarText(absent)).isNull();
            assertThat(JsonNodes.nonBlankText(absent)).isNull();
            assertThat(JsonNodes.numberOrNull(absent)).isNull();
            assertThat(JsonNodes.longOrNull(absent)).isNull();
            assertThat(JsonNodes.longOrDefault(absent, 7)).isEqualTo(7);
        }
    }

    @Test
    void readersHandleTypes() {
        JsonNode root = mapper.readTree("{\"s\":\"x\",\"n\":3,\"b\":\"  \",\"o\":{\"a\":1}}");
        assertThat(JsonNodes.textOrNull(root.get("s"))).isEqualTo("x");
        assertThat(JsonNodes.textOrNull(root.get("n"))).isEqualTo("3");
        assertThat(JsonNodes.scalarText(root.get("o"))).isNull();
        assertThat(JsonNodes.nonBlankText(root.get("b"))).isNull();
        assertThat(JsonNodes.nonBlankText(root.get("o"))).isNull();
        assertThat(JsonNodes.numberOrNull(root.get("n"))).isEqualTo(3.0);
        assertThat(JsonNodes.numberOrNull(root.get("s"))).isNull();
        assertThat(JsonNodes.longOrNull(root.get("n"))).isEqualTo(3L);
        assertThat(JsonNodes.longOrDefault(root.get("s"), -1)).isEqualTo(-1);
    }

    @Test
    void writersAndAnsi() {
        ObjectNode out = mapper.createObjectNode();
        JsonNodes.putIfNotNull(out, "a", null);
        JsonNodes.putIfNotNull(out, "b", "v");
        JsonNodes.putNullableText(out, "c", null);
        JsonNodes.putNumberIfPresent(out, "d", mapper.readTree("5"));
        JsonNodes.putNumberIfPresent(out, "e", mapper.readTree("\"5\""));
        assertThat(out.toString()).isEqualTo("{\"b\":\"v\",\"c\":null,\"d\":5}");
        assertThat(JsonNodes.stripAnsi("\u001B[31mERROR\u001B[0m x")).isEqualTo("ERROR x");
    }

    @Test
    void mapperOmitsNullPojoPropertiesButKeepsNodeNulls() {
        record Sample(String a, String b) {
        }
        JsonMapper configured = new JsonConfig().springLensJsonMapper();
        assertThat(configured.writeValueAsString(new Sample("x", null))).isEqualTo("{\"a\":\"x\"}");
        ObjectNode node = configured.createObjectNode();
        node.putNull("httpStatus");
        assertThat(configured.writeValueAsString(node)).isEqualTo("{\"httpStatus\":null}");
    }
}
