package dev.springlens.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ToolResultsTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void serializesResultsAsCompactJson() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("section", "beans");
        result.put("count", 2);

        String json = ToolResults.run(jsonMapper, "test_tool", () -> result);

        assertThat(json).isEqualTo("{\"section\":\"beans\",\"count\":2}");
        assertThat(json).doesNotContain("\n", ": ");
    }

    @Test
    void convertsDomainExceptionsToErrorObjectsWithCodeMessageAndHint() {
        String json = ToolResults.run(jsonMapper, "test_tool", () -> {
            throw new SpringLensException("METHOD_NOT_ALLOWED", "DELETE is not allowed.", "Use GET.");
        });

        assertThat(json).isEqualTo(
                "{\"error\":\"METHOD_NOT_ALLOWED\",\"message\":\"DELETE is not allowed.\",\"hint\":\"Use GET.\"}");
    }

    @Test
    void omitsHintWhenAbsent() {
        String json = ToolResults.run(jsonMapper, "test_tool", () -> {
            throw new SpringLensException("EMPTY_SQL", "SQL is empty.");
        });

        JsonNode node = jsonMapper.readTree(json);
        assertThat(node.get("error").asString()).isEqualTo("EMPTY_SQL");
        assertThat(node.get("message").asString()).isEqualTo("SQL is empty.");
        assertThat(node.has("hint")).isFalse();
    }

    @Test
    void hidesUnexpectedExceptionDetailsAndReturnsInternalError() {
        String json = ToolResults.run(jsonMapper, "test_tool", () -> {
            throw new IllegalStateException("top-secret internal detail");
        });

        JsonNode node = jsonMapper.readTree(json);
        assertThat(node.get("error").asString()).isEqualTo("INTERNAL_ERROR");
        assertThat(node.get("message").asString())
                .contains("test_tool")
                .doesNotContain("top-secret")
                .doesNotContain("IllegalStateException");
        assertThat(node.has("hint")).isFalse();
    }

    @Test
    void errorJsonHandlesNullFields() {
        JsonNode node = jsonMapper.readTree(ToolResults.errorJson(jsonMapper, null, null, " "));

        assertThat(node.get("error").asString()).isEqualTo("ERROR");
        assertThat(node.get("message").asString()).isEqualTo("Unexpected error.");
        assertThat(node.has("hint")).isFalse();
    }
}
