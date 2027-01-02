package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.LoggerLevels;
import dev.springlens.client.TargetHttpClient;
import dev.springlens.client.TargetHttpClient.PreparedRequest;
import dev.springlens.service.LogTailService.LogSnapshot;
import dev.springlens.service.LogTailService.ReadResult;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class BurstDebugServiceTest {

    private static final String LOGGER = "com.example.OrderService";
    private static final String REQUESTED = "DEBUG";

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ActuatorClient actuatorClient;
    private TargetHttpClient targetHttpClient;
    private LogTailService logTailService;
    private BurstDebugService service;
    private PreparedRequest preparedRequest;
    private LogSnapshot snapshot;

    @BeforeEach
    void setUp() {
        actuatorClient = mock(ActuatorClient.class);
        targetHttpClient = mock(TargetHttpClient.class);
        logTailService = mock(LogTailService.class);
        service = new BurstDebugService(actuatorClient, targetHttpClient, logTailService, new TraceCoordinator(),
                jsonMapper);
        preparedRequest = new PreparedRequest("GET", URI.create("http://localhost:8080/api/orders/42"),
                Map.of(), null);
        snapshot = new LogSnapshot(Path.of("/tmp/app.log"), 50L, "key", 50L);
    }

    private void stubHappyPath(LoggerLevels original, LoggerLevels afterRestore, List<String> lines) {
        when(actuatorClient.getLoggerLevels(LOGGER)).thenReturn(original, afterRestore);
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest)).thenReturn(new HttpCallResult(200, 15L, "ok", false, null));
        when(logTailService.readNew(eq(snapshot), eq(LogTailService.DEBUG_MAX_LINES),
                eq(LogTailService.DEBUG_MAX_BYTES))).thenReturn(new ReadResult(lines, false));
    }

    @Test
    void raisesLevelCallsTargetCapturesLinesAndRestoresInOrder() {
        stubHappyPath(new LoggerLevels("INFO", "INFO"), new LoggerLevels("INFO", "INFO"),
                List.of("2026-12-29 17:00:00.000 DEBUG 1 --- [app] [exec] c.e.OrderService : loading order 42"));

        ObjectNode out = service.debugBurst(LOGGER, "debug", "GET", "/api/orders/42", null);

        InOrder order = inOrder(actuatorClient, targetHttpClient, logTailService);
        order.verify(targetHttpClient).prepare("GET", "/api/orders/42", null, null);
        order.verify(actuatorClient).getLoggerLevels(LOGGER);
        order.verify(actuatorClient).setLoggerLevel(LOGGER, REQUESTED);
        order.verify(logTailService).snapshot();
        order.verify(targetHttpClient).execute(preparedRequest);
        order.verify(logTailService).settle();
        order.verify(logTailService).readNew(snapshot, LogTailService.DEBUG_MAX_LINES,
                LogTailService.DEBUG_MAX_BYTES);
        order.verify(actuatorClient).setLoggerLevel(LOGGER, "INFO");
        order.verify(actuatorClient).getLoggerLevels(LOGGER);

        assertThat(out.get("loggerName").asString()).isEqualTo(LOGGER);
        assertThat(out.get("requestedLevel").asString()).isEqualTo("DEBUG");
        assertThat(out.get("originalConfiguredLevel").asString()).isEqualTo("INFO");
        assertThat(out.get("originalEffectiveLevel").asString()).isEqualTo("INFO");
        assertThat(out.get("method").asString()).isEqualTo("GET");
        assertThat(out.get("path").asString()).isEqualTo("/api/orders/42");
        assertThat(out.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(out.get("durationMs").asLong()).isEqualTo(15L);
        assertThat(out.get("lineCount").asInt()).isEqualTo(1);
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.get("lineTruncated").asBoolean()).isFalse();
        assertThat(out.get("lines").get(0).asString()).contains("loading order 42");
        assertThat(out.get("levelRestored").asBoolean()).isTrue();
        assertThat(out.get("restoreAttempts").asInt()).isEqualTo(1);
        assertThat(out.has("restoreError")).isFalse();
        assertThat(out.has("error")).isFalse();
    }

    @Test
    void restoresNullConfiguredLevelWithNullToKeepInheritance() {
        stubHappyPath(new LoggerLevels(null, "INFO"), new LoggerLevels(null, "INFO"), List.of());

        ObjectNode out = service.debugBurst(LOGGER, "TRACE", "GET", "/api/orders/42", null);

        verify(actuatorClient).setLoggerLevel(LOGGER, "TRACE");
        verify(actuatorClient).setLoggerLevel(LOGGER, null);
        assertThat(out.get("originalConfiguredLevel").isNull()).isTrue();
        assertThat(out.get("originalEffectiveLevel").asString()).isEqualTo("INFO");
        assertThat(out.get("levelRestored").asBoolean()).isTrue();
        assertThat(out.get("restoreAttempts").asInt()).isEqualTo(1);
    }

    @Test
    void restoresOriginalLevelEvenWhenTheTargetCallThrows() {
        when(actuatorClient.getLoggerLevels(LOGGER))
                .thenReturn(new LoggerLevels("WARN", "WARN"), new LoggerLevels("WARN", "WARN"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenThrow(new SpringLensException("TARGET_UNREACHABLE", "target down"));

        ObjectNode out = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        verify(actuatorClient).setLoggerLevel(LOGGER, "DEBUG");
        verify(actuatorClient).setLoggerLevel(LOGGER, "WARN");
        verify(actuatorClient, times(2)).getLoggerLevels(LOGGER);
        assertThat(out.get("levelRestored").asBoolean()).isTrue();
        assertThat(out.get("restoreAttempts").asInt()).isEqualTo(1);
        assertThat(out.get("error").asString()).isEqualTo("TARGET_UNREACHABLE");
        assertThat(out.get("message").asString()).isEqualTo("target down");
        assertThat(out.get("lineCount").asInt()).isZero();
    }

    @Test
    void restoresOriginalLevelEvenWhenAnUnexpectedRuntimeExceptionEscapes() {
        when(actuatorClient.getLoggerLevels(LOGGER))
                .thenReturn(new LoggerLevels("INFO", "INFO"), new LoggerLevels("INFO", "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest)).thenThrow(new IllegalStateException("boom"));

        IllegalStateException ex = catchThrowableOfType(
                () -> service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null),
                IllegalStateException.class);

        assertThat(ex).isNotNull();
        verify(actuatorClient).setLoggerLevel(LOGGER, "DEBUG");
        verify(actuatorClient).setLoggerLevel(LOGGER, "INFO");
        verify(actuatorClient, times(2)).getLoggerLevels(LOGGER);
        verify(actuatorClient).clearPreparedAuthorization();
    }

    @Test
    void restoresLevelWhenLogFileIsMissingAndReturnsLogError() {
        when(actuatorClient.getLoggerLevels(LOGGER))
                .thenReturn(new LoggerLevels("INFO", "INFO"), new LoggerLevels("INFO", "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenThrow(new SpringLensException("LOG_FILE_NOT_FOUND", "Log file missing."));

        ObjectNode out = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        verify(actuatorClient).setLoggerLevel(LOGGER, "DEBUG");
        verify(actuatorClient).setLoggerLevel(LOGGER, "INFO");
        verify(actuatorClient, times(2)).getLoggerLevels(LOGGER);
        verify(targetHttpClient, never()).execute(any());
        assertThat(out.get("error").asString()).isEqualTo("LOG_FILE_NOT_FOUND");
        assertThat(out.get("levelRestored").asBoolean()).isTrue();
        assertThat(out.get("lineCount").asInt()).isZero();
    }

    @Test
    void restoresLevelEvenWhenTheRaisePostFails() {
        when(actuatorClient.getLoggerLevels(LOGGER))
                .thenReturn(new LoggerLevels(null, "INFO"), new LoggerLevels(null, "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        doThrow(new SpringLensException("LOGGER_LEVEL_REJECTED", "rejected"))
                .when(actuatorClient).setLoggerLevel(LOGGER, "TRACE");
        when(logTailService.snapshot()).thenReturn(snapshot);

        ObjectNode out = service.debugBurst(LOGGER, "TRACE", "GET", "/api/orders/42", null);

        verify(actuatorClient).setLoggerLevel(LOGGER, "TRACE");
        verify(actuatorClient).setLoggerLevel(LOGGER, null);
        verify(actuatorClient, times(2)).getLoggerLevels(LOGGER);
        verifyNoInteractions(logTailService);
        assertThat(out.get("error").asString()).isEqualTo("LOGGER_LEVEL_REJECTED");
        assertThat(out.get("levelRestored").asBoolean()).isTrue();
    }

    @Test
    void retriesOnceWhenTheRestorePostFailsAndReportsSuccess() {
        when(actuatorClient.getLoggerLevels(LOGGER))
                .thenReturn(new LoggerLevels("INFO", "INFO"), new LoggerLevels("INFO", "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest)).thenReturn(new HttpCallResult(200, 3L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));
        doThrow(new SpringLensException("ACTUATOR_HTTP_ERROR", "temporary failure"))
                .doNothing()
                .when(actuatorClient).setLoggerLevel(LOGGER, "INFO");

        ObjectNode out = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        verify(actuatorClient, times(2)).setLoggerLevel(LOGGER, "INFO");
        verify(actuatorClient, times(2)).getLoggerLevels(LOGGER);
        assertThat(out.get("levelRestored").asBoolean()).isTrue();
        assertThat(out.get("restoreAttempts").asInt()).isEqualTo(2);
        assertThat(out.has("restoreError")).isFalse();
    }

    @Test
    void retriesOnceWhenVerificationShowsAWrongLevelThenSucceeds() {
        when(actuatorClient.getLoggerLevels(LOGGER)).thenReturn(
                new LoggerLevels("INFO", "INFO"),
                new LoggerLevels("DEBUG", "DEBUG"),
                new LoggerLevels("INFO", "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest)).thenReturn(new HttpCallResult(200, 3L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));

        ObjectNode out = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        verify(actuatorClient, times(2)).setLoggerLevel(LOGGER, "INFO");
        verify(actuatorClient, times(3)).getLoggerLevels(LOGGER);
        assertThat(out.get("levelRestored").asBoolean()).isTrue();
        assertThat(out.get("restoreAttempts").asInt()).isEqualTo(2);
    }

    @Test
    void reportsFailureAfterTwoUnsuccessfulRestoreAttempts() {
        when(actuatorClient.getLoggerLevels(LOGGER)).thenReturn(new LoggerLevels("INFO", "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest)).thenReturn(new HttpCallResult(200, 3L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));
        doThrow(new SpringLensException("ACTUATOR_HTTP_ERROR", "actuator still broken"))
                .when(actuatorClient).setLoggerLevel(LOGGER, "INFO");

        ObjectNode out = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        verify(actuatorClient, times(2)).setLoggerLevel(LOGGER, "INFO");
        verify(actuatorClient, times(1)).getLoggerLevels(LOGGER);
        assertThat(out.get("levelRestored").asBoolean()).isFalse();
        assertThat(out.get("restoreAttempts").asInt()).isEqualTo(2);
        assertThat(out.get("restoreError").asString()).contains("ACTUATOR_HTTP_ERROR");
        assertThat(out.get("httpStatus").asInt()).isEqualTo(200);
    }

    @Test
    void masksSecretsInFailureMessageAndHint() {
        when(actuatorClient.getLoggerLevels(LOGGER))
                .thenReturn(new LoggerLevels("INFO", "INFO"), new LoggerLevels("INFO", "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest)).thenThrow(new SpringLensException("TARGET_UNREACHABLE",
                "failed with password=hunter2", "Authorization: Bearer top.secret.token"));

        ObjectNode failure = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        assertThat(failure.get("error").asString()).isEqualTo("TARGET_UNREACHABLE");
        assertThat(failure.get("message").asString()).contains("***MASKED***").doesNotContain("hunter2");
        assertThat(failure.get("hint").asString()).contains("***MASKED***").doesNotContain("top.secret.token");
        assertThat(failure.get("levelRestored").asBoolean()).isTrue();
    }

    @Test
    void masksSecretsInRestoreError() {
        when(actuatorClient.getLoggerLevels(LOGGER)).thenReturn(new LoggerLevels("INFO", "INFO"));
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest)).thenReturn(new HttpCallResult(200, 3L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));
        doThrow(new SpringLensException("ACTUATOR_HTTP_ERROR", "restore failed for token=abc123"))
                .when(actuatorClient).setLoggerLevel(LOGGER, "INFO");

        ObjectNode restoreFailure = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        assertThat(restoreFailure.get("levelRestored").asBoolean()).isFalse();
        assertThat(restoreFailure.get("restoreError").asString()).contains("***MASKED***").doesNotContain("abc123");
    }

    @Test
    void initialGetFailureProducesErrorWithoutAnyModification() {
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
        when(actuatorClient.getLoggerLevels(LOGGER))
                .thenThrow(new SpringLensException("LOGGER_NOT_FOUND", "no such logger"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null),
                SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("LOGGER_NOT_FOUND");
        verify(actuatorClient, never()).setLoggerLevel(anyString(), any());
        verifyNoInteractions(logTailService);
        verify(targetHttpClient, never()).execute(any());
    }

    @Test
    void masksSecretsAndShortensLongLines() {
        String longLine = "DEBUG " + "x".repeat(BurstDebugService.MAX_LINE_CHARS + 500);
        stubHappyPath(new LoggerLevels("INFO", "INFO"), new LoggerLevels("INFO", "INFO"),
                List.of("Authorization: Bearer super.secret.token", "password=hunter2", longLine));

        ObjectNode out = service.debugBurst(LOGGER, "DEBUG", "GET", "/api/orders/42", null);

        String lines = out.get("lines").toString();
        assertThat(lines).doesNotContain("super.secret.token", "hunter2");
        assertThat(lines).contains("***MASKED***");
        assertThat(out.get("lineCount").asInt()).isEqualTo(3);
        assertThat(out.get("lineTruncated").asBoolean()).isTrue();
        assertThat(out.get("lines").get(2).asString()).hasSize(BurstDebugService.MAX_LINE_CHARS);
        assertThat(out.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void rejectsInvalidLevelsAndLoggerNamesBeforeAnyInteraction() {
        SpringLensException level = catchThrowableOfType(
                () -> service.debugBurst(LOGGER, "INFO", "GET", "/api/orders/42", null), SpringLensException.class);
        assertThat(level.getCode()).isEqualTo("INVALID_LOG_LEVEL");

        SpringLensException blank = catchThrowableOfType(
                () -> service.debugBurst(LOGGER, "  ", "GET", "/api/orders/42", null), SpringLensException.class);
        assertThat(blank.getCode()).isEqualTo("INVALID_LOG_LEVEL");

        SpringLensException name = catchThrowableOfType(
                () -> service.debugBurst("com.example Service", "DEBUG", "GET", "/api/orders/42", null),
                SpringLensException.class);
        assertThat(name.getCode()).isEqualTo("INVALID_LOGGER_NAME");

        SpringLensException blankName = catchThrowableOfType(
                () -> service.debugBurst(" ", "DEBUG", "GET", "/api/orders/42", null), SpringLensException.class);
        assertThat(blankName.getCode()).isEqualTo("INVALID_LOGGER_NAME");

        verifyNoInteractions(actuatorClient, targetHttpClient, logTailService);
    }

    @Test
    void invalidTargetRequestIsRejectedBeforeChangingAnyLevel() {
        when(targetHttpClient.prepare("DELETE", "/api/orders/42", null, null))
                .thenThrow(new SpringLensException("METHOD_NOT_ALLOWED", "nope"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.debugBurst(LOGGER, "DEBUG", "DELETE", "/api/orders/42", null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("METHOD_NOT_ALLOWED");
        verifyNoInteractions(actuatorClient, logTailService);
    }
}
