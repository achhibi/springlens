package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import dev.springlens.SpringLensException;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.TargetHttpClient;
import dev.springlens.client.TargetHttpClient.PreparedRequest;
import dev.springlens.service.LogTailService.LogSnapshot;
import dev.springlens.service.LogTailService.ReadResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class EndpointLogTraceServiceTest {

    private static final String INFO_ORDER = "2026-12-29 17:00:00.000 INFO 1 --- [app] [exec-1] "
            + "com.example.OrderService : loaded order 42";
    private static final String DEBUG_REPO = "2026-12-29 17:00:00.001 DEBUG 1 --- [app] [exec-1] "
            + "com.example.OrderRepository : select query";
    private static final String WARN_OTHER = "2026-12-29 17:00:00.002 WARN 1 --- [app] [exec-1] "
            + "com.example.PaymentClient : retrying password=supersecret token=abc123";

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private TargetHttpClient targetHttpClient;
    private LogTailService logTailService;
    private EndpointLogTraceService service;
    private PreparedRequest preparedRequest;
    private LogSnapshot snapshot;

    @BeforeEach
    void setUp() {
        targetHttpClient = mock(TargetHttpClient.class);
        logTailService = mock(LogTailService.class);
        service = new EndpointLogTraceService(targetHttpClient, logTailService, new LogLineParser(),
                new TraceCoordinator(), jsonMapper);
        preparedRequest = new PreparedRequest("GET", URI.create("http://localhost:8080/api/orders/42"),
                Map.of(), null);
        snapshot = new LogSnapshot(Path.of("/tmp/app.log"), 100L, "key", 100L);
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
    }

    @Test
    void snapshotsLogBeforeCallReadsOnlyNewLinesAndReturnsCountsAndEntries() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 42L, "{\"id\":42}", false, null));
        when(logTailService.readNew(snapshot, LogTailService.LOG_TRACE_MAX_LINES,
                LogTailService.LOG_TRACE_MAX_BYTES))
                .thenReturn(new ReadResult(List.of(INFO_ORDER, DEBUG_REPO, WARN_OTHER), false));

        ObjectNode out = service.trace("GET", "/api/orders/42", null, null, null, null, false);

        InOrder order = inOrder(targetHttpClient, logTailService);
        order.verify(targetHttpClient).prepare("GET", "/api/orders/42", null, null);
        order.verify(logTailService).snapshot();
        order.verify(targetHttpClient).execute(preparedRequest);
        order.verify(logTailService).settle();
        order.verify(logTailService).readNew(snapshot, LogTailService.LOG_TRACE_MAX_LINES,
                LogTailService.LOG_TRACE_MAX_BYTES);

        assertThat(out.get("method").asString()).isEqualTo("GET");
        assertThat(out.get("path").asString()).isEqualTo("/api/orders/42");
        assertThat(out.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(out.get("durationMs").asLong()).isEqualTo(42L);
        assertThat(out.has("levelFilter")).isFalse();
        assertThat(out.has("loggerFilter")).isFalse();
        assertThat(out.get("includeStackTrace").asBoolean()).isFalse();
        assertThat(out.get("log").get("linesRead").asInt()).isEqualTo(3);
        assertThat(out.get("log").get("truncated").asBoolean()).isFalse();
        assertThat(out.has("log")).isTrue();
        assertThat(out.get("log").has("error")).isFalse();
        assertThat(out.get("totalCount").asInt()).isEqualTo(3);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(3);
        assertThat(out.get("count").asInt()).isEqualTo(3);
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.get("lineTruncated").asBoolean()).isFalse();
        assertThat(out.get("counts").get("info").asInt()).isEqualTo(1);
        assertThat(out.get("counts").get("debug").asInt()).isEqualTo(1);
        assertThat(out.get("counts").get("warn").asInt()).isEqualTo(1);
        assertThat(out.get("entries").size()).isEqualTo(3);
        JsonNode warn = out.get("entries").get(2);
        assertThat(warn.get("level").asString()).isEqualTo("WARN");
        assertThat(warn.get("logger").asString()).isEqualTo("com.example.PaymentClient");
        assertThat(warn.get("message").asString())
                .contains("retrying")
                .contains("***MASKED***")
                .doesNotContain("supersecret")
                .doesNotContain("abc123");
        assertThat(out.get("responsePreview").asString()).isEqualTo("{\"id\":42}");
        assertThat(out.get("responsePreviewTruncated").asBoolean()).isFalse();
    }

    @Test
    void filtersByMinimumLevelAndLoggerNameCaseInsensitively() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 5L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenReturn(new ReadResult(List.of(INFO_ORDER, DEBUG_REPO, WARN_OTHER), false));

        ObjectNode out = service.trace("GET", "/api/orders/42", null, null, "debug", "ORDER", false);

        assertThat(out.get("levelFilter").asString()).isEqualTo("DEBUG");
        assertThat(out.get("loggerFilter").asString()).isEqualTo("ORDER");
        assertThat(out.get("totalCount").asInt()).isEqualTo(3);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(2);
        assertThat(out.get("entries").size()).isEqualTo(2);
        assertThat(out.get("entries").get(0).get("logger").asString()).isEqualTo("com.example.OrderService");
        assertThat(out.get("entries").get(1).get("logger").asString()).isEqualTo("com.example.OrderRepository");
    }

    @Test
    void appliesLevelFilterWithoutLoggerFilter() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 5L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenReturn(new ReadResult(List.of(INFO_ORDER, DEBUG_REPO, WARN_OTHER), false));

        ObjectNode out = service.trace("GET", "/api/orders/42", null, null, "WARN", null, false);

        assertThat(out.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(out.get("entries").get(0).get("level").asString()).isEqualTo("WARN");
    }

    @Test
    void includesStackTraceAndRootCauseOnlyWhenRequested() {
        List<String> lines = List.of(
                "2026-12-29 17:00:00.003 ERROR 1 --- [app] [exec-1] com.example.OrderService : boom",
                "java.lang.IllegalStateException: outer",
                "\tat com.example.OrderService.load(OrderService.java:10)",
                "Caused by: java.sql.SQLException: db down");
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(500, 9L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(lines, false));

        ObjectNode withStack = service.trace("GET", "/api/orders/42", null, null, "ERROR", "OrderService", true);
        JsonNode entry = withStack.get("entries").get(0);
        assertThat(entry.get("stackTrace").size()).isEqualTo(3);
        assertThat(entry.get("rootCause").asString()).isEqualTo("java.sql.SQLException: db down");

        ObjectNode withoutStack = service.trace("GET", "/api/orders/42", null, null, "ERROR", "OrderService", false);
        JsonNode plain = withoutStack.get("entries").get(0);
        assertThat(plain.has("stackTrace")).isFalse();
        assertThat(plain.has("rootCause")).isFalse();
    }

    @Test
    void invalidLevelFilterOrTooLongLoggerFilterIsRejectedBeforeReadingTheLog() {
        SpringLensException badLevel = catchThrowableOfType(
                () -> service.trace("GET", "/api/orders/42", null, null, "VERBOSE", null, null),
                SpringLensException.class);
        assertThat(badLevel.getCode()).isEqualTo("INVALID_LEVEL_FILTER");
        verifyNoInteractions(logTailService);
        verify(targetHttpClient, never()).execute(any());

        String tooLong = "x".repeat(ToolArguments.MAX_FILTER_LENGTH + 1);
        SpringLensException badFilter = catchThrowableOfType(
                () -> service.trace("GET", "/api/orders/42", null, null, null, tooLong, null),
                SpringLensException.class);
        assertThat(badFilter.getCode()).isEqualTo("FILTER_TOO_LONG");
        verifyNoInteractions(logTailService);
        verify(targetHttpClient, never()).execute(any());
    }

    @Test
    void invalidRequestIsRejectedBeforeAnyLogOrNetworkInteraction() {
        when(targetHttpClient.prepare("DELETE", "/api/orders/42", null, null))
                .thenThrow(new SpringLensException("METHOD_NOT_ALLOWED", "nope"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.trace("DELETE", "/api/orders/42", null, null, null, null, null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("METHOD_NOT_ALLOWED");
        verifyNoInteractions(logTailService);
        verify(targetHttpClient, never()).execute(any());
    }

    @Test
    void propagatesSnapshotFailureWithoutCallingTheTarget() {
        when(logTailService.snapshot()).thenThrow(new SpringLensException("LOG_FILE_NOT_FOUND", "Missing log."));

        SpringLensException ex = catchThrowableOfType(
                () -> service.trace("GET", "/api/orders/42", null, null, null, null, null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("LOG_FILE_NOT_FOUND");
        verify(targetHttpClient, never()).execute(any());
        verify(logTailService, never()).settle();
    }

    @Test
    void returnsHttpResultAndLogErrorWhenReadingAfterTheCallFails() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 8L, "ok", false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenThrow(new SpringLensException("LOG_READ_FAILED", "disk error", "check disk"));

        ObjectNode out = service.trace("GET", "/api/orders/42", null, null, null, null, null);

        assertThat(out.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(out.get("totalCount").asInt()).isZero();
        assertThat(out.get("log").get("linesRead").asInt()).isZero();
        assertThat(out.get("log").get("error").get("code").asString()).isEqualTo("LOG_READ_FAILED");
        assertThat(out.get("log").get("error").get("hint").asString()).isEqualTo("check disk");
    }

    @Test
    void marksTruncationForCappedEntriesLinesAndLogRead() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < EndpointLogTraceService.MAX_ENTRIES + 5; i++) {
            lines.add("2026-12-29 17:00:00.000 INFO 1 --- [app] [exec] com.example.App : line-" + i);
        }
        String longMessage = "2026-12-29 17:00:00.000 WARN 1 --- [app] [exec] com.example.App : "
                + "y".repeat(EndpointLogTraceService.MAX_TEXT_CHARS + 50);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 1L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenReturn(new ReadResult(List.of(longMessage), true));

        ObjectNode out = service.trace("GET", "/api/orders/42", null, null, null, null, false);
        assertThat(out.get("log").get("truncated").asBoolean()).isTrue();
        assertThat(out.get("lineTruncated").asBoolean()).isTrue();
        assertThat(out.get("entries").get(0).get("message").asString()).endsWith("...");
        assertThat(out.get("entries").get(0).get("message").asString())
                .hasSize(EndpointLogTraceService.MAX_TEXT_CHARS);

        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(lines, false));
        ObjectNode capped = service.trace("GET", "/api/orders/42", null, null, null, null, false);
        assertThat(capped.get("totalCount").asInt()).isEqualTo(lines.size());
        assertThat(capped.get("matchedCount").asInt()).isEqualTo(lines.size());
        assertThat(capped.get("count").asInt()).isEqualTo(EndpointLogTraceService.MAX_ENTRIES);
        assertThat(capped.get("truncated").asBoolean()).isTrue();
        assertThat(capped.get("entries").size()).isEqualTo(EndpointLogTraceService.MAX_ENTRIES);
    }

    @Test
    void reportsTransportFailuresWithNullStatus() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(null, 12L, null, false, "Connection refused"));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));

        ObjectNode out = service.trace("GET", "/api/orders/42", null, null, null, null, null);

        assertThat(out.get("httpStatus").isNull()).isTrue();
        assertThat(out.get("httpError").asString()).isEqualTo("Connection refused");
        assertThat(out.get("durationMs").asLong()).isEqualTo(12L);
    }

    @Test
    void masksSecretsInPathAndLoggerAndTruncatesStackLinesWhenRequested() {
        String secretPath = "/api/orders?token=secret-token-value";
        PreparedRequest secretRequest = new PreparedRequest("GET",
                URI.create("http://localhost:8080" + secretPath), Map.of(), null);
        when(targetHttpClient.prepare("GET", secretPath, null, null)).thenReturn(secretRequest);
        String longLoggerLine = "2026-12-29 17:00:00.000 ERROR 1 --- [app] [exec] "
                + "com.example.SecretLogger : " + "z".repeat(EndpointLogTraceService.MAX_TEXT_CHARS + 10);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(secretRequest))
                .thenReturn(new HttpCallResult(200, 1L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(longLoggerLine), false));

        ObjectNode out = service.trace("GET", secretPath, null, null, null, null, true);

        assertThat(out.get("path").asString()).contains("***MASKED***").doesNotContain("secret-token-value");
        assertThat(out.get("lineTruncated").asBoolean()).isTrue();
        assertThat(out.get("entries").get(0).get("message").asString()).endsWith("...");
    }

    @Test
    void callsReadNewOncePerTrace() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 1L, null, false, null));
        when(logTailService.readNew(eq(snapshot), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));

        service.trace("GET", "/api/orders/42", null, null, null, null, null);

        verify(logTailService, times(1)).readNew(eq(snapshot), eq(LogTailService.LOG_TRACE_MAX_LINES),
                eq(LogTailService.LOG_TRACE_MAX_BYTES));
    }
}
