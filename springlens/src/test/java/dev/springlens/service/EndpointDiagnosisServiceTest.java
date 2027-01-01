package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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

class EndpointDiagnosisServiceTest {

    private static final String SQL_ITEM = "2026-12-29 17:00:00.001 DEBUG 1 --- [app] [exec] "
            + "org.hibernate.SQL : select o.product_id from order_items o where o.order_id=?";
    private static final String WARN_LINE = "2026-12-29 17:00:00.002 WARN 1 --- [app] [exec] "
            + "com.example.PaymentClient : slow call apiKey=abc123";
    private static final String ERROR_LINE = "2026-12-29 17:00:00.003 ERROR 1 --- [app] [exec] "
            + "com.example.OrderService : failed to load order";
    private static final String STACK_LINE = "\tat com.example.OrderService.load(OrderService.java:42)";
    private static final String CAUSED_BY = "Caused by: java.sql.SQLException: connection refused";

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private TargetHttpClient targetHttpClient;
    private LogTailService logTailService;
    private EndpointDiagnosisService service;
    private PreparedRequest preparedRequest;
    private LogSnapshot snapshot;

    @BeforeEach
    void setUp() {
        targetHttpClient = mock(TargetHttpClient.class);
        logTailService = mock(LogTailService.class);
        service = new EndpointDiagnosisService(targetHttpClient, logTailService, new LogLineParser(),
                new SqlLogParser(jsonMapper), new TraceCoordinator(), jsonMapper);
        preparedRequest = new PreparedRequest("GET", URI.create("http://localhost:8080/api/orders/42"),
                Map.of(), null);
        snapshot = new LogSnapshot(Path.of("/tmp/app.log"), 100L, "key", 100L);
        when(targetHttpClient.prepare("GET", "/api/orders/42", null, null)).thenReturn(preparedRequest);
    }

    @Test
    void combinesHttpSqlAlertsLogEventsAndResponsePreviewInOneCall() {
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            lines.add(SQL_ITEM.replace("order_id=?", "order_id=" + i));
        }
        lines.add(WARN_LINE);
        lines.add(ERROR_LINE);
        lines.add(STACK_LINE);
        lines.add(CAUSED_BY);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(500, 77L, "{\"error\":\"boom\",\"token\":\"***MASKED***\"}", false,
                        null));
        when(logTailService.readNew(snapshot, LogTailService.DIAGNOSE_MAX_LINES,
                LogTailService.DIAGNOSE_MAX_BYTES))
                .thenReturn(new ReadResult(lines, false));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, null, null);

        InOrder order = inOrder(targetHttpClient, logTailService);
        order.verify(targetHttpClient).prepare("GET", "/api/orders/42", null, null);
        order.verify(logTailService).snapshot();
        order.verify(targetHttpClient).execute(preparedRequest);
        order.verify(logTailService).settle();
        order.verify(logTailService).readNew(snapshot, LogTailService.DIAGNOSE_MAX_LINES,
                LogTailService.DIAGNOSE_MAX_BYTES);

        assertThat(out.get("method").asString()).isEqualTo("GET");
        assertThat(out.get("path").asString()).isEqualTo("/api/orders/42");
        assertThat(out.get("httpStatus").asInt()).isEqualTo(500);
        assertThat(out.get("durationMs").asLong()).isEqualTo(77L);
        assertThat(out.get("log").get("linesRead").asInt()).isEqualTo(lines.size());
        assertThat(out.get("log").get("truncated").asBoolean()).isFalse();
        assertThat(out.get("log").has("error")).isFalse();

        JsonNode sql = out.get("sql");
        assertThat(sql.get("sqlCount").asInt()).isEqualTo(4);
        assertThat(sql.get("distinctQueryCount").asInt()).isEqualTo(1);
        assertThat(sql.get("nPlusOneThreshold").asInt()).isEqualTo(3);
        assertThat(sql.get("nPlusOneAlerts").size()).isEqualTo(1);
        assertThat(sql.get("nPlusOneAlerts").get(0).get("count").asInt()).isEqualTo(4);
        assertThat(sql.get("queries").get(0).get("sql").asString()).doesNotContain("order_id=1");

        JsonNode logs = out.get("logs");
        assertThat(logs.get("count").asInt()).isEqualTo(2);
        assertThat(logs.get("counts").get("warn").asInt()).isEqualTo(1);
        assertThat(logs.get("counts").get("error").asInt()).isEqualTo(1);
        assertThat(logs.get("truncated").asBoolean()).isFalse();
        assertThat(logs.get("lineTruncated").asBoolean()).isFalse();
        assertThat(logs.get("rootCausesTruncated").asBoolean()).isFalse();
        assertThat(logs.get("events").size()).isEqualTo(2);
        JsonNode warn = logs.get("events").get(0);
        assertThat(warn.get("level").asString()).isEqualTo("WARN");
        assertThat(warn.get("message").asString()).contains("***MASKED***").doesNotContain("abc123");
        JsonNode error = logs.get("events").get(1);
        assertThat(error.get("rootCause").asString()).isEqualTo("java.sql.SQLException: connection refused");
        assertThat(error.has("stackTrace")).isFalse();
        assertThat(logs.get("rootCauses").size()).isEqualTo(1);
        assertThat(logs.get("rootCauses").get(0).asString()).isEqualTo("java.sql.SQLException: connection refused");

        assertThat(out.get("responsePreview").asString()).contains("***MASKED***").doesNotContain("xyz");
        assertThat(out.get("responsePreviewTruncated").asBoolean()).isFalse();
    }

    @Test
    void doesNotAlterHttpStatusZeroOrEmptyPreview() {
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(204, 1L, "", false, null));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, false, false);

        assertThat(out.get("httpStatus").asInt()).isEqualTo(204);
        assertThat(out.has("responsePreview")).isFalse();
    }

    @Test
    void skipsLogFileEntirelyWhenSqlAndLogsAreDisabled() {
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(404, 3L, "not found", false, null));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, false, false);

        verifyNoInteractions(logTailService);
        assertThat(out.get("httpStatus").asInt()).isEqualTo(404);
        assertThat(out.has("log")).isFalse();
        assertThat(out.has("sql")).isFalse();
        assertThat(out.has("logs")).isFalse();
        assertThat(out.get("responsePreview").asString()).isEqualTo("not found");
    }

    @Test
    void honorsIndependentIncludeSqlAndIncludeLogsFlags() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 5L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));

        ObjectNode sqlOnly = service.diagnose("GET", "/api/orders/42", null, null, true, false);
        assertThat(sqlOnly.has("sql")).isTrue();
        assertThat(sqlOnly.has("logs")).isFalse();
        assertThat(sqlOnly.has("log")).isTrue();

        ObjectNode logsOnly = service.diagnose("GET", "/api/orders/42", null, null, false, true);
        assertThat(logsOnly.has("sql")).isFalse();
        assertThat(logsOnly.has("logs")).isTrue();
        assertThat(logsOnly.has("log")).isTrue();
    }

    @Test
    void snapshotFailureBeforeCallPropagatesWhenLogsAreNeeded() {
        when(logTailService.snapshot()).thenThrow(new SpringLensException("LOG_FILE_NOT_FOUND", "Missing log."));

        SpringLensException ex = catchThrowableOfType(
                () -> service.diagnose("GET", "/api/orders/42", null, null, null, null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("LOG_FILE_NOT_FOUND");
        verify(targetHttpClient, never()).execute(any());
        verify(logTailService, never()).settle();
    }

    @Test
    void readFailureAfterCallIsExposedInLogErrorWithoutMaskingHttpResult() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 8L, "ok", false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenThrow(new SpringLensException("LOG_READ_FAILED", "disk error"));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, null, null);

        assertThat(out.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(out.get("log").get("error").get("code").asString()).isEqualTo("LOG_READ_FAILED");
        assertThat(out.get("sql").get("sqlCount").asInt()).isZero();
        assertThat(out.get("logs").get("count").asInt()).isZero();
    }

    @Test
    void invalidRequestIsRejectedBeforeLogInteraction() {
        when(targetHttpClient.prepare("DELETE", "/api/orders/42", null, null))
                .thenThrow(new SpringLensException("METHOD_NOT_ALLOWED", "nope"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.diagnose("DELETE", "/api/orders/42", null, null, null, null),
                SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("METHOD_NOT_ALLOWED");
        verifyNoInteractions(logTailService);
    }

    @Test
    void capsWarnAndErrorEventsAndDeduplicatesRootCauses() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < EndpointDiagnosisService.MAX_EVENTS + 5; i++) {
            lines.add("2026-12-29 17:00:00." + String.format("%03d", i % 1000)
                    + " ERROR 1 --- [app] [exec] com.example.App : failure-" + i);
            lines.add("Caused by: java.lang.IllegalStateException: same-cause");
        }
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(500, 2L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(lines, false));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, null, null);

        JsonNode logs = out.get("logs");
        assertThat(logs.get("count").asInt()).isEqualTo(EndpointDiagnosisService.MAX_EVENTS);
        assertThat(logs.get("truncated").asBoolean()).isTrue();
        assertThat(logs.get("rootCauses").size()).isEqualTo(1);
        assertThat(logs.get("events").size()).isEqualTo(EndpointDiagnosisService.MAX_EVENTS);
    }

    @Test
    void marksLineTruncationWhenALogMessageExceedsLimit() {
        String huge = "2026-12-29 17:00:00.000 ERROR 1 --- [app] [exec] com.example.App : "
                + "w".repeat(EndpointDiagnosisService.MAX_TEXT_CHARS + 20);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(500, 2L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenReturn(new ReadResult(List.of(huge), false));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, null, null);

        assertThat(out.get("logs").get("lineTruncated").asBoolean()).isTrue();
        assertThat(out.get("logs").get("events").get(0).get("message").asString()).endsWith("...");
    }

    @Test
    void truncatesAggregatedRootCauseSummaryAtNamedLimitAndFlagsIt() {
        String longCause = "Caused by: java.lang.IllegalStateException: "
                + "r".repeat(EndpointDiagnosisService.MAX_ROOT_CAUSE_SUMMARY_CHARS + 40);
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(500, 2L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenReturn(new ReadResult(List.of(ERROR_LINE, longCause), false));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, null, null);

        JsonNode logs = out.get("logs");
        assertThat(logs.get("rootCauses").get(0).asString())
                .hasSize(EndpointDiagnosisService.MAX_ROOT_CAUSE_SUMMARY_CHARS)
                .endsWith("...");
        assertThat(logs.get("rootCausesTruncated").asBoolean()).isTrue();
        // L'événement détaillé conserve sa propre limite (500 caractères) : la cause tient sans
        // troncature à ce niveau.
        assertThat(logs.get("events").get(0).get("rootCause").asString()).doesNotEndWith("...");
        assertThat(logs.get("lineTruncated").asBoolean()).isFalse();
    }

    @Test
    void capsAggregatedRootCausesAndFlagsTruncation() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < EndpointDiagnosisService.MAX_ROOT_CAUSES + 2; i++) {
            lines.add("2026-12-29 17:00:00." + String.format("%03d", i)
                    + " ERROR 1 --- [app] [exec] com.example.App : failure-" + i);
            lines.add("Caused by: java.lang.IllegalStateException: distinct-cause-" + i);
        }
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(500, 2L, null, false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(lines, false));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, null, null);

        JsonNode logs = out.get("logs");
        assertThat(logs.get("rootCauses").size()).isEqualTo(EndpointDiagnosisService.MAX_ROOT_CAUSES);
        assertThat(logs.get("rootCausesTruncated").asBoolean()).isTrue();
        assertThat(logs.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void masksSecretsInPathAndReportsTransportFailure() {
        String secretPath = "/api/orders?password=topsecret";
        PreparedRequest secretRequest = new PreparedRequest("GET",
                URI.create("http://localhost:8080" + secretPath), Map.of(), null);
        when(targetHttpClient.prepare("GET", secretPath, null, null)).thenReturn(secretRequest);
        when(targetHttpClient.execute(secretRequest))
                .thenReturn(new HttpCallResult(null, 10L, null, false, "Connection refused"));

        ObjectNode out = service.diagnose("GET", secretPath, null, null, false, false);

        assertThat(out.get("path").asString()).contains("***MASKED***").doesNotContain("topsecret");
        assertThat(out.get("httpStatus").isNull()).isTrue();
        assertThat(out.get("httpError").asString()).isEqualTo("Connection refused");
    }

    @Test
    void truncationFlagFromLogTailIsPropagated() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 1L, "", false, null));
        when(logTailService.readNew(eq(snapshot), eq(LogTailService.DIAGNOSE_MAX_LINES),
                eq(LogTailService.DIAGNOSE_MAX_BYTES)))
                .thenReturn(new ReadResult(List.of(), true));

        ObjectNode out = service.diagnose("GET", "/api/orders/42", null, null, null, null);

        assertThat(out.get("log").get("truncated").asBoolean()).isTrue();
        assertThat(out.has("responsePreview")).isFalse();
    }
}
