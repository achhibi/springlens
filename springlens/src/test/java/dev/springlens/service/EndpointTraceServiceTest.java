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
import java.util.List;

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

class EndpointTraceServiceTest {

    private static final String SQL_ITEMS = "2026-12-29 17:00:00.001 DEBUG 1 --- [app] [exec-1] org.hibernate.SQL : "
            + "select o1_0.product_id from order_items o1_0 where o1_0.order_id=?";
    private static final String SQL_ORDERS = "2026-12-29 17:00:00.002 DEBUG 1 --- [app] [exec-1] org.hibernate.SQL : "
            + "select o1_0.id from orders o1_0 where o1_0.id=?";

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private TargetHttpClient targetHttpClient;
    private LogTailService logTailService;
    private EndpointTraceService service;
    private PreparedRequest preparedRequest;
    private LogSnapshot snapshot;

    @BeforeEach
    void setUp() {
        targetHttpClient = mock(TargetHttpClient.class);
        logTailService = mock(LogTailService.class);
        service = new EndpointTraceService(targetHttpClient, logTailService,
                new SqlLogParser(jsonMapper), new TraceCoordinator(), jsonMapper);
        preparedRequest = new PreparedRequest("GET", URI.create("http://localhost:8080/api/orders?page=0"),
                java.util.Map.of(), null);
        snapshot = new LogSnapshot(Path.of("/tmp/app.log"), 100L, "key-1", 100L);
        when(targetHttpClient.prepare("GET", "/api/orders?page=0", null, null)).thenReturn(preparedRequest);
    }

    @Test
    void snapshotsLogBeforeCallingParsesOnlyNewLinesAndReportsNAndOneAlerts() {
        List<String> newLines = List.of(
                SQL_ITEMS.replace("order_id=?", "order_id=1"),
                SQL_ITEMS.replace("order_id=?", "order_id=2"),
                SQL_ITEMS.replace("order_id=?", "order_id=3"),
                SQL_ITEMS.replace("order_id=?", "order_id=4"),
                SQL_ORDERS.replace("id=?", "id=1"));
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 42L, "{\"content\":[]}", false, null));
        when(logTailService.readNew(snapshot, LogTailService.TRACE_MAX_LINES, LogTailService.TRACE_MAX_BYTES))
                .thenReturn(new ReadResult(newLines, false));

        ObjectNode out = service.trace("GET", "/api/orders?page=0", null, null);

        InOrder order = inOrder(targetHttpClient, logTailService);
        order.verify(targetHttpClient).prepare("GET", "/api/orders?page=0", null, null);
        order.verify(logTailService).snapshot();
        order.verify(targetHttpClient).execute(preparedRequest);
        order.verify(logTailService).settle();
        order.verify(logTailService).readNew(snapshot, LogTailService.TRACE_MAX_LINES, LogTailService.TRACE_MAX_BYTES);

        assertThat(out.get("method").asString()).isEqualTo("GET");
        assertThat(out.get("path").asString()).isEqualTo("/api/orders?page=0");
        assertThat(out.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(out.get("durationMs").asLong()).isEqualTo(42L);
        assertThat(out.has("httpError")).isFalse();
        assertThat(out.get("sqlCount").asInt()).isEqualTo(5);
        assertThat(out.get("distinctQueryCount").asInt()).isEqualTo(2);
        assertThat(out.get("nPlusOneThreshold").asInt()).isEqualTo(3);

        JsonNode alerts = out.get("nPlusOneAlerts");
        assertThat(alerts.size()).isEqualTo(1);
        assertThat(alerts.get(0).get("sql").asString())
                .isEqualTo("select o1_0.product_id from order_items o1_0 where o1_0.order_id = ?");
        assertThat(alerts.get(0).get("count").asInt()).isEqualTo(4);

        JsonNode queries = out.get("queries");
        assertThat(queries.size()).isEqualTo(2);
        assertThat(queries.get(0).get("count").asInt()).isEqualTo(4);
        assertThat(queries.get(1).get("count").asInt()).isEqualTo(1);
        assertThat(queries.toString()).doesNotContain("order_id=1", "order_id=4");

        assertThat(out.get("log").get("linesRead").asInt()).isEqualTo(5);
        assertThat(out.get("log").get("truncated").asBoolean()).isFalse();
        assertThat(out.get("log").has("error")).isFalse();
        assertThat(out.get("responsePreview").asString()).isEqualTo("{\"content\":[]}");
        assertThat(out.get("responsePreviewTruncated").asBoolean()).isFalse();
    }

    @Test
    void doesNotAlertWhenAQueryRunsExactlyThreeTimes() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 5L, "", false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(
                SQL_ORDERS.replace("id=?", "id=1"),
                SQL_ORDERS.replace("id=?", "id=2"),
                SQL_ORDERS.replace("id=?", "id=3")), false));

        ObjectNode out = service.trace("GET", "/api/orders?page=0", null, null);

        assertThat(out.get("nPlusOneAlerts").size()).isZero();
        assertThat(out.get("queries").get(0).get("count").asInt()).isEqualTo(3);
        assertThat(out.has("responsePreview")).isFalse();
    }

    @Test
    void reportsFiveHundredsAsNormalResults() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(500, 30L, "{\"error\":\"boom\"}", false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));

        ObjectNode out = service.trace("GET", "/api/orders?page=0", null, null);

        assertThat(out.get("httpStatus").asInt()).isEqualTo(500);
        assertThat(out.has("httpError")).isFalse();
        assertThat(out.get("sqlCount").asInt()).isZero();
        assertThat(out.get("responsePreview").asString()).isEqualTo("{\"error\":\"boom\"}");
    }

    @Test
    void reportsTransportFailuresWithNullStatusAndHttpError() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(null, 12L, null, false, "Connection refused or unreachable target"));
        when(logTailService.readNew(any(), anyInt(), anyInt())).thenReturn(new ReadResult(List.of(), false));

        ObjectNode out = service.trace("GET", "/api/orders?page=0", null, null);

        assertThat(out.get("httpStatus").isNull()).isTrue();
        assertThat(out.get("httpError").asString()).isEqualTo("Connection refused or unreachable target");
        assertThat(out.get("durationMs").asLong()).isEqualTo(12L);
        assertThat(out.get("sqlCount").asInt()).isZero();
    }

    @Test
    void stillReturnsHttpResultWhenNewLogLinesCannotBeRead() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 8L, "ok", false, null));
        when(logTailService.readNew(any(), anyInt(), anyInt()))
                .thenThrow(new SpringLensException("LOG_FILE_NOT_FOUND", "Log file disappeared."));

        ObjectNode out = service.trace("GET", "/api/orders?page=0", null, null);

        assertThat(out.get("httpStatus").asInt()).isEqualTo(200);
        assertThat(out.get("sqlCount").asInt()).isZero();
        assertThat(out.get("log").get("linesRead").asInt()).isZero();
        assertThat(out.get("log").get("truncated").asBoolean()).isFalse();
        assertThat(out.get("log").get("error").get("code").asString()).isEqualTo("LOG_FILE_NOT_FOUND");
    }

    @Test
    void propagatesLogErrorWhenSnapshotFailsBeforeCallingTheTarget() {
        when(logTailService.snapshot()).thenThrow(new SpringLensException("LOG_FILE_NOT_FOUND", "Missing log."));

        SpringLensException ex = catchThrowableOfType(
                () -> service.trace("GET", "/api/orders?page=0", null, null), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("LOG_FILE_NOT_FOUND");
        verify(targetHttpClient, never()).execute(any());
        verify(logTailService, never()).settle();
    }

    @Test
    void invalidRequestIsRejectedBeforeAnyLogOrNetworkInteraction() {
        when(targetHttpClient.prepare("DELETE", "/api/orders", null, null))
                .thenThrow(new SpringLensException("METHOD_NOT_ALLOWED", "nope"));

        SpringLensException ex = catchThrowableOfType(
                () -> service.trace("DELETE", "/api/orders", null, null), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("METHOD_NOT_ALLOWED");
        verifyNoInteractions(logTailService);
        verify(targetHttpClient, never()).execute(any());
    }

    @Test
    void marksLogTruncationAndUsesConfiguredCaps() {
        when(logTailService.snapshot()).thenReturn(snapshot);
        when(targetHttpClient.execute(preparedRequest))
                .thenReturn(new HttpCallResult(200, 1L, null, false, null));
        when(logTailService.readNew(eq(snapshot), eq(LogTailService.TRACE_MAX_LINES),
                eq(LogTailService.TRACE_MAX_BYTES)))
                .thenReturn(new ReadResult(List.of(SQL_ORDERS.replace("id=?", "id=1")), true));

        ObjectNode out = service.trace("GET", "/api/orders?page=0", null, null);

        assertThat(out.get("log").get("truncated").asBoolean()).isTrue();
        assertThat(out.get("sqlCount").asInt()).isEqualTo(1);
    }
}
