package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class ActuatorMetricsServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ActuatorClient actuatorClient;
    private ActuatorMetricsService service;

    @BeforeEach
    void setUp() {
        actuatorClient = mock(ActuatorClient.class);
        service = new ActuatorMetricsService(actuatorClient, jsonMapper);
    }

    @Test
    void listsAvailableMetricNamesSortedAndCapped() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode names = payload.putArray("names");
        names.add("jvm.memory.used");
        names.add("http.server.requests");
        names.add("process.cpu.usage");
        when(actuatorClient.getJson("/metrics")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("totalCount").asInt()).isEqualTo(3);
        assertThat(out.get("count").asInt()).isEqualTo(3);
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.get("names").get(0).asString()).isEqualTo("http.server.requests");
        assertThat(out.get("names").get(1).asString()).isEqualTo("jvm.memory.used");
        assertThat(out.get("names").get(2).asString()).isEqualTo("process.cpu.usage");
    }

    @Test
    void capsMetricNameListAtMaximum() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode names = payload.putArray("names");
        for (int i = 0; i < ActuatorMetricsService.MAX_NAMES + 7; i++) {
            names.add("metric." + String.format("%04d", i));
        }
        when(actuatorClient.getJson("/metrics")).thenReturn(payload);

        ObjectNode out = service.inspect("  ", null);

        assertThat(out.get("totalCount").asInt()).isEqualTo(ActuatorMetricsService.MAX_NAMES + 7);
        assertThat(out.get("count").asInt()).isEqualTo(ActuatorMetricsService.MAX_NAMES);
        assertThat(out.get("names").size()).isEqualTo(ActuatorMetricsService.MAX_NAMES);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void listsMetricsWhenMetricIsBlankString() {
        ObjectNode payload = jsonMapper.createObjectNode();
        payload.putArray("names").add("jvm.threads.live");
        when(actuatorClient.getJson("/metrics")).thenReturn(payload);

        ObjectNode out = service.inspect("", null);

        assertThat(out.get("names").size()).isEqualTo(1);
        verify(actuatorClient).getJson("/metrics");
    }

    @Test
    void invalidMetricListPayloadReturnsActuatorInvalidResponse() {
        ObjectNode payload = jsonMapper.createObjectNode();
        payload.put("names", "not-an-array");
        when(actuatorClient.getJson("/metrics")).thenReturn(payload);

        SpringLensException ex = catchThrowableOfType(() -> service.inspect(null, null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("ACTUATOR_INVALID_RESPONSE");
    }

    @Test
    void detailsMetricWithEncodedTagFiltersAndMaskedAvailableTags() {
        String body = """
                {
                  "name": "http.server.requests",
                  "description": "Request duration",
                  "baseUnit": "seconds",
                  "measurements": [
                    {"statistic": "COUNT", "value": 12},
                    {"statistic": "TOTAL_TIME", "value": 1.25}
                  ],
                  "availableTags": [
                    {"tag": "uri", "values": ["/api/orders", "/api/orders?token=abc123"]},
                    {"tag": "apiKey", "values": ["raw-key-value"]}
                  ]
                }
                """;
        when(actuatorClient.getJson("/metrics/http.server.requests?tag=uri%3A%2Fapi%2Forders%3Fpage%3D0"
                + "&tag=method%3AGET")).thenReturn(jsonMapper.readTree(body));

        ObjectNode out = service.inspect("http.server.requests",
                "{\"uri\":\"/api/orders?page=0\",\"method\":\"GET\"}");

        verify(actuatorClient).getJson("/metrics/http.server.requests?tag=uri%3A%2Fapi%2Forders%3Fpage%3D0"
                + "&tag=method%3AGET");
        assertThat(out.get("name").asString()).isEqualTo("http.server.requests");
        assertThat(out.get("description").asString()).isEqualTo("Request duration");
        assertThat(out.get("baseUnit").asString()).isEqualTo("seconds");
        assertThat(out.get("tags").get("uri").asString()).isEqualTo("/api/orders?page=0");
        assertThat(out.get("tags").get("method").asString()).isEqualTo("GET");
        assertThat(out.get("measurements").size()).isEqualTo(2);
        assertThat(out.get("measurements").get(0).get("statistic").asString()).isEqualTo("COUNT");
        assertThat(out.get("measurements").get(0).get("value").asInt()).isEqualTo(12);
        assertThat(out.get("measurements").get(1).get("value").asDouble()).isEqualTo(1.25);
        assertThat(out.get("truncated").asBoolean()).isFalse();

        JsonNode availableTags = out.get("availableTags");
        assertThat(availableTags.size()).isEqualTo(2);
        assertThat(availableTags.get(0).get("tag").asString()).isEqualTo("uri");
        assertThat(availableTags.get(0).get("values").get(0).asString()).isEqualTo("/api/orders");
        assertThat(availableTags.get(0).get("values").get(1).asString())
                .contains("***MASKED***").doesNotContain("abc123");
        assertThat(availableTags.get(1).get("tag").asString()).isEqualTo("apiKey");
        assertThat(availableTags.get(1).get("values").get(0).asString()).isEqualTo("***MASKED***");
    }

    @Test
    void masksSensitiveRequestedTagValuesInResponseEcho() {
        String body = """
                {"name":"custom.metric","measurements":[],"availableTags":[]}
                """;
        when(actuatorClient.getJson("/metrics/custom.metric?tag=token%3Asecret-value"))
                .thenReturn(jsonMapper.readTree(body));

        ObjectNode out = service.inspect("custom.metric", "{\"token\":\"secret-value\"}");

        assertThat(out.get("tags").get("token").asString()).isEqualTo("***MASKED***");
        assertThat(out.toString()).doesNotContain("secret-value");
    }

    @Test
    void returnsMetricNotFoundOnActuator404() {
        when(actuatorClient.getJson("/metrics/no.such.metric")).thenThrow(
                new SpringLensException("ACTUATOR_ENDPOINT_NOT_FOUND", "Actuator endpoint was not found (HTTP 404)."));

        SpringLensException ex = catchThrowableOfType(() -> service.inspect("no.such.metric", null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("METRIC_NOT_FOUND");
        assertThat(ex.getMessage()).contains("no.such.metric");
        assertThat(ex.getHint()).contains("inspect_actuator_metrics");
    }

    @Test
    void propagatesNon404ActuatorErrorsUnchanged() {
        when(actuatorClient.getJson("/metrics/http.server.requests")).thenThrow(
                new SpringLensException("ACTUATOR_ACCESS_DENIED", "denied", "allow local access"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.inspect("http.server.requests", null), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("ACTUATOR_ACCESS_DENIED");
        assertThat(ex.getHint()).isEqualTo("allow local access");
    }

    @Test
    void capsMeasurementsAndAvailableTagsAndReportsTruncation() {
        ObjectNode payload = jsonMapper.createObjectNode();
        payload.put("name", "big.metric");
        ArrayNode measurements = payload.putArray("measurements");
        for (int i = 0; i < ActuatorMetricsService.MAX_MEASUREMENTS + 3; i++) {
            measurements.addObject().put("statistic", "S" + i).put("value", i);
        }
        ArrayNode available = payload.putArray("availableTags");
        for (int i = 0; i < ActuatorMetricsService.MAX_AVAILABLE_TAGS + 2; i++) {
            ObjectNode tag = available.addObject();
            tag.put("tag", "tag" + i);
            ArrayNode values = tag.putArray("values");
            for (int j = 0; j < ActuatorMetricsService.MAX_AVAILABLE_TAG_VALUES + 2; j++) {
                values.add("v" + j);
            }
        }
        when(actuatorClient.getJson("/metrics/big.metric")).thenReturn(payload);

        ObjectNode out = service.inspect("big.metric", null);

        assertThat(out.get("measurements").size()).isEqualTo(ActuatorMetricsService.MAX_MEASUREMENTS);
        assertThat(out.get("availableTags").size()).isEqualTo(ActuatorMetricsService.MAX_AVAILABLE_TAGS);
        assertThat(out.get("availableTags").get(0).get("values").size())
                .isEqualTo(ActuatorMetricsService.MAX_AVAILABLE_TAG_VALUES);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void rejectsInvalidMetricNamesBeforeCallingActuator() {
        for (String invalid : List.of("http/server", "a b", "metric\tname", "x".repeat(201))) {
            SpringLensException ex = catchThrowableOfType(() -> service.inspect(invalid, null),
                    SpringLensException.class);
            assertThat(ex.getCode()).as("metric '%s'", invalid).isEqualTo("INVALID_ARGUMENT");
        }
        verifyNoInteractions(actuatorClient);
    }

    @Test
    void rejectsInvalidTagsJsonBeforeCallingActuator() {
        String[] invalidTags = {
                "not json",
                "[\"uri\"]",
                "{\"bad tag\":\"x\"}",
                "{\"uri\":{\"nested\":true}}",
                "{\"uri\":\"line\\nbreak\"}",
                "{\"" + "k".repeat(101) + "\":\"x\"}" };
        for (String tags : invalidTags) {
            SpringLensException ex = catchThrowableOfType(
                    () -> service.inspect("http.server.requests", tags), SpringLensException.class);
            assertThat(ex.getCode()).as("tags '%s'", tags).isEqualTo("INVALID_ARGUMENT");
        }
        verifyNoInteractions(actuatorClient);
    }

    @Test
    void rejectsTooManyTagsAndTagsWithoutMetric() {
        StringBuilder manyTags = new StringBuilder("{");
        for (int i = 0; i <= ActuatorMetricsService.MAX_TAGS; i++) {
            if (i > 0) {
                manyTags.append(',');
            }
            manyTags.append("\"tag").append(i).append("\":\"v").append(i).append('"');
        }
        manyTags.append('}');

        SpringLensException tooMany = catchThrowableOfType(
                () -> service.inspect("http.server.requests", manyTags.toString()), SpringLensException.class);
        assertThat(tooMany.getCode()).isEqualTo("INVALID_ARGUMENT");

        SpringLensException noMetric = catchThrowableOfType(
                () -> service.inspect(null, "{\"uri\":\"/api/orders\"}"), SpringLensException.class);
        assertThat(noMetric.getCode()).isEqualTo("INVALID_ARGUMENT");
        verify(actuatorClient, never()).getJson(anyString());
    }

    @Test
    void reportsUnexpectedMetricPayloadShape() {
        when(actuatorClient.getJson("/metrics/http.server.requests")).thenReturn(jsonMapper.readTree("[]"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.inspect("http.server.requests", null), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("ACTUATOR_INVALID_RESPONSE");
    }

    @Test
    void handlesMetricWithoutNameOrAvailableTags() {
        when(actuatorClient.getJson("/metrics/minimal.metric"))
                .thenReturn(jsonMapper.readTree("{\"measurements\":[{\"statistic\":\"COUNT\",\"value\":\"N/A\"}]}"));

        ObjectNode out = service.inspect("minimal.metric", null);

        assertThat(out.get("name").asString()).isEqualTo("minimal.metric");
        assertThat(out.get("measurements").get(0).get("value").asString()).isEqualTo("N/A");
        assertThat(out.has("availableTags")).isFalse();
        assertThat(out.has("description")).isFalse();
        assertThat(out.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void filtersNonObjectMeasurementsAndTagsSafely() {
        ObjectNode payload = jsonMapper.createObjectNode();
        payload.put("name", "weird.metric");
        ArrayNode measurements = payload.putArray("measurements");
        measurements.add("not-an-object");
        measurements.addObject().put("statistic", "COUNT").put("value", 1);
        ArrayNode available = payload.putArray("availableTags");
        available.add("not-an-object");
        ObjectNode tag = available.addObject();
        tag.put("tag", "uri");
        tag.putArray("values").add(42);
        when(actuatorClient.getJson("/metrics/weird.metric")).thenReturn(payload);

        ObjectNode out = service.inspect("weird.metric", null);

        assertThat(out.get("measurements").size()).isEqualTo(1);
        assertThat(out.get("availableTags").size()).isEqualTo(1);
        assertThat(out.get("availableTags").get(0).get("values").get(0).asString()).isEqualTo("42");
    }

    @Test
    void listMetricsIgnoresBlankOrNonScalarNames() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ArrayNode names = payload.putArray("names");
        names.add("valid.metric");
        names.add("  ");
        names.addObject().put("nested", true);
        when(actuatorClient.getJson("/metrics")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("totalCount").asInt()).isEqualTo(1);
        assertThat(out.get("names").get(0).asString()).isEqualTo("valid.metric");
    }

    @Test
    void preservesPlainTextValueForNonNumericMeasurement() {
        List<String> checked = new ArrayList<>();
        ObjectNode payload = jsonMapper.createObjectNode();
        payload.put("name", "text.metric");
        payload.putArray("measurements").addObject().put("statistic", "MODE").put("value", "steady");
        when(actuatorClient.getJson("/metrics/text.metric")).thenReturn(payload);

        ObjectNode out = service.inspect("text.metric", null);

        assertThat(out.get("measurements").get(0).get("value").asString()).isEqualTo("steady");
        checked.add("ok");
        assertThat(checked).containsExactly("ok");
    }
}
