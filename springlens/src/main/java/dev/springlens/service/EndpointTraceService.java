package dev.springlens.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import dev.springlens.SpringLensException;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.TargetHttpClient;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.NPlusOneDetector.Alert;
import dev.springlens.service.NPlusOneDetector.QueryCount;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code trace_endpoint_sql} tool.
 *
 * <p>Trace sequence:</p>
 * <ol>
 *   <li>complete HTTP request validation ({@link TargetHttpClient#prepare}) before any side effect;</li>
 *   <li>exclusive lock acquisition for log/trace ({@link TraceCoordinator});</li>
 *   <li>log file position snapshot <em>before</em> the call;</li>
 *   <li>HTTP call to the target (4xx/5xx statuses are normal results, transport errors are exposed in {@code httpError});</li>
 *   <li>short flush wait for appenders, reading only lines added since the snapshot (capped by
 *       {@link LogTailService#TRACE_MAX_LINES} and {@link LogTailService#TRACE_MAX_BYTES}),
 *       SQL extraction, normalization and N+1 detection;</li>
 *   <li>assembly of the compact JSON response.</li>
 * </ol>
 *
 * <p>A log file reading error after the call does not fail the tool: it is logged as
 * {@code WARN} and exposed in {@code log.error}. A snapshot error, however, is propagated
 * before the target call.</p>
 */
@Service
public class EndpointTraceService {

    private static final Logger log = LoggerFactory.getLogger(EndpointTraceService.class);

    private final TargetHttpClient targetHttpClient;
    private final LogTailService logTailService;
    private final SqlLogParser sqlLogParser;
    private final TraceCoordinator traceCoordinator;
    private final JsonMapper jsonMapper;

    /**
     * Creates the endpoint trace service.
     *
     * @param targetHttpClient HTTP client to the target application
     * @param logTailService incremental log file reading
     * @param sqlLogParser SQL extraction and normalization from log lines
     * @param traceCoordinator exclusive lock shared with {@code debug_burst}
     * @param jsonMapper Jackson mapper used to build the response
     */
    public EndpointTraceService(TargetHttpClient targetHttpClient, LogTailService logTailService,
            SqlLogParser sqlLogParser, TraceCoordinator traceCoordinator, JsonMapper jsonMapper) {
        this.targetHttpClient = targetHttpClient;
        this.logTailService = logTailService;
        this.sqlLogParser = sqlLogParser;
        this.traceCoordinator = traceCoordinator;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Calls a target endpoint and returns the SQL logged during the call, with N+1 alerts.
     *
     * @param method allowed HTTP method ({@code GET}, {@code HEAD}, {@code OPTIONS}, {@code POST})
     * @param path relative path starting with {@code /}
     * @param headersJson optional JSON object of headers
     * @param body optional body (allowed only with {@code POST})
     * @return the compact JSON trace response
     * @throws SpringLensException if the request is invalid or if the log file snapshot
     *         fails before the target call
     */
    public ObjectNode trace(String method, String path, String headersJson, String body) {
        // Validate the request before taking the lock or touching the log.
        TargetHttpClient.PreparedRequest request = targetHttpClient.prepare(method, path, headersJson, body);
        // Complete any OAuth2 browser login before taking the lock or snapshotting the log.
        targetHttpClient.prepareAuthorization(request);
        return traceCoordinator.runExclusive(() -> doTrace(request, path));
    }

    private ObjectNode doTrace(TargetHttpClient.PreparedRequest request, String originalPath) {
        // 1. Log file end position BEFORE the HTTP call.
        LogTailService.LogSnapshot snapshot = logTailService.snapshot();

        // 2. Call the target. 4xx/5xx are normal results; transport failures go in httpError.
        HttpCallResult call = targetHttpClient.execute(request);

        // 3. Let async appenders flush, then read only what was added since the snapshot.
        logTailService.settle();
        LogTailService.ReadResult read = null;
        SpringLensException logError = null;
        try {
            read = logTailService.readNew(snapshot, LogTailService.TRACE_MAX_LINES, LogTailService.TRACE_MAX_BYTES);
        }
        catch (SpringLensException ex) {
            logError = ex;
            log.warn("Could not read new log lines for trace of {} {}: {}", request.method(), request.uri().getPath(), ex.getMessage());
        }

        List<String> normalized = read == null ? List.of() : sqlLogParser.parse(read.lines());
        List<QueryCount> queries = NPlusOneDetector.aggregate(normalized);
        List<Alert> alerts = NPlusOneDetector.alerts(queries);

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("method", request.method());
        out.put("path", SecretMasker.maskText(originalPath));
        call.writeStatusTo(out);
        out.put("sqlCount", normalized.size());
        out.put("distinctQueryCount", queries.size());
        out.put("nPlusOneThreshold", NPlusOneDetector.DEFAULT_THRESHOLD);

        ArrayNode alertsNode = out.putArray("nPlusOneAlerts");
        for (Alert alert : alerts) {
            ObjectNode alertNode = alertsNode.addObject();
            alertNode.put("sql", alert.sql());
            alertNode.put("count", alert.count());
        }
        ArrayNode queriesNode = out.putArray("queries");
        for (QueryCount query : queries) {
            ObjectNode queryNode = queriesNode.addObject();
            queryNode.put("sql", query.sql());
            queryNode.put("count", query.count());
        }

        ObjectNode logNode = out.putObject("log");
        int linesRead = read == null ? 0 : read.lines().size();
        logNode.put("linesRead", linesRead);
        logNode.put("truncated", read != null && read.truncated());
        if (logError != null) {
            ObjectNode errorNode = logNode.putObject("error");
            errorNode.put("code", logError.getCode());
            errorNode.put("message", logError.getMessage());
            if (logError.getHint() != null) {
                errorNode.put("hint", logError.getHint());
            }
        }

        call.writePreviewTo(out);
        return out;
    }
}
