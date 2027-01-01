package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class LoggersInspectionServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ActuatorClient actuatorClient;
    private LoggersInspectionService service;

    @BeforeEach
    void setUp() {
        actuatorClient = mock(ActuatorClient.class);
        service = new LoggersInspectionService(actuatorClient, jsonMapper);
    }

    private ObjectNode payload() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ObjectNode loggers = payload.putObject("loggers");
        loggers.putObject("ROOT").put("configuredLevel", "INFO").put("effectiveLevel", "INFO");
        loggers.putObject("com.example.OrderService").putNull("configuredLevel").put("effectiveLevel", "DEBUG");
        loggers.putObject("org.hibernate.SQL").put("configuredLevel", "trace").put("effectiveLevel", "TRACE");
        loggers.putObject("com.example.NoLevel");
        return payload;
    }

    @Test
    void listsLoggersSortedWithConfiguredAndEffectiveLevels() {
        when(actuatorClient.getJson("/loggers")).thenReturn(payload());

        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("totalCount").asInt()).isEqualTo(4);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(4);
        assertThat(out.get("count").asInt()).isEqualTo(4);
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.has("filter")).isFalse();
        assertThat(out.get("onlyConfigured").asBoolean()).isFalse();
        JsonNode loggers = out.get("loggers");
        assertThat(loggers.get(0).get("name").asString()).isEqualTo("ROOT");
        assertThat(loggers.get(1).get("name").asString()).isEqualTo("com.example.NoLevel");
        assertThat(loggers.get(2).get("name").asString()).isEqualTo("com.example.OrderService");
        assertThat(loggers.get(3).get("name").asString()).isEqualTo("org.hibernate.SQL");
        assertThat(loggers.get(2).get("configuredLevel").isNull()).isTrue();
        assertThat(loggers.get(2).get("effectiveLevel").asString()).isEqualTo("DEBUG");
        assertThat(loggers.get(3).get("configuredLevel").asString()).isEqualTo("TRACE");
    }

    @Test
    void filtersByNameCaseInsensitivelyAndOnlyConfigured() {
        when(actuatorClient.getJson("/loggers")).thenReturn(payload());

        ObjectNode byName = service.inspect("HIBERNATE", null);
        assertThat(byName.get("filter").asString()).isEqualTo("HIBERNATE");
        assertThat(byName.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(byName.get("loggers").get(0).get("name").asString()).isEqualTo("org.hibernate.SQL");

        ObjectNode configured = service.inspect(null, true);
        assertThat(configured.get("onlyConfigured").asBoolean()).isTrue();
        assertThat(configured.get("totalCount").asInt()).isEqualTo(4);
        assertThat(configured.get("matchedCount").asInt()).isEqualTo(2);
        assertThat(configured.get("loggers").size()).isEqualTo(2);
        assertThat(configured.get("loggers").get(0).get("name").asString()).isEqualTo("ROOT");
        assertThat(configured.get("loggers").get(1).get("name").asString()).isEqualTo("org.hibernate.SQL");
    }

    @Test
    void capsLoggersAtMaximum() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ObjectNode loggers = payload.putObject("loggers");
        for (int i = 0; i < LoggersInspectionService.MAX_LOGGERS + 3; i++) {
            loggers.putObject(String.format("logger.%04d", i)).put("effectiveLevel", "INFO");
        }
        when(actuatorClient.getJson("/loggers")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null);

        assertThat(out.get("totalCount").asInt()).isEqualTo(LoggersInspectionService.MAX_LOGGERS + 3);
        assertThat(out.get("count").asInt()).isEqualTo(LoggersInspectionService.MAX_LOGGERS);
        assertThat(out.get("loggers").size()).isEqualTo(LoggersInspectionService.MAX_LOGGERS);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void rejectsInvalidPayloadAndTooLongFilter() {
        when(actuatorClient.getJson("/loggers")).thenReturn(jsonMapper.createObjectNode());

        SpringLensException invalidPayload = catchThrowableOfType(() -> service.inspect(null, null),
                SpringLensException.class);
        assertThat(invalidPayload.getCode()).isEqualTo("ACTUATOR_INVALID_RESPONSE");

        SpringLensException tooLong = catchThrowableOfType(
                () -> service.inspect("x".repeat(ToolArguments.MAX_FILTER_LENGTH + 1), null),
                SpringLensException.class);
        assertThat(tooLong.getCode()).isEqualTo("FILTER_TOO_LONG");
    }

    @Test
    void rejectsTooLongFilterBeforeCallingActuator() {
        SpringLensException ex = catchThrowableOfType(
                () -> service.inspect("x".repeat(ToolArguments.MAX_FILTER_LENGTH + 1), null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("FILTER_TOO_LONG");
        verifyNoInteractions(actuatorClient);
    }

    @Test
    void masksSecretsInLoggerNamesAndIgnoresBlankLevels() {
        ObjectNode payload = jsonMapper.createObjectNode();
        ObjectNode loggers = payload.putObject("loggers");
        loggers.putObject("com.example.Logger?token=abc123").put("configuredLevel", " ").put("effectiveLevel", "info");
        when(actuatorClient.getJson("/loggers")).thenReturn(payload);

        ObjectNode out = service.inspect(null, null);

        JsonNode logger = out.get("loggers").get(0);
        assertThat(logger.get("name").asString()).contains("***MASKED***").doesNotContain("abc123");
        assertThat(logger.get("configuredLevel").isNull()).isTrue();
        assertThat(logger.get("effectiveLevel").asString()).isEqualTo("INFO");
    }
}
