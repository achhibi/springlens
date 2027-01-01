package dev.springlens.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.TargetHttpClient;
import dev.springlens.json.JsonNodes;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.LogLineParser.LogEntry;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code trace_endpoint_logs} tool: calls a target application endpoint and
 * returns the log lines emitted during the call, filtered by minimum level and/or logger name,
 * without modifying any log level.
 *
 * <p>The sequence is identical to {@code trace_endpoint_sql}: complete request validation,
 * exclusive lock {@link TraceCoordinator}, log file snapshot before the call, HTTP call,
 * flush wait then reading only the added lines (capped by
 * {@link LogTailService#LOG_TRACE_MAX_LINES} and {@link LogTailService#LOG_TRACE_MAX_BYTES}).
 * Lines are then analyzed by {@link LogLineParser}, filtered on their metadata
 * (level, logger), masked by {@link SecretMasker} and truncated before return.
 * A maximum of {@value #MAX_ENTRIES} entries is returned.</p>
 */
@Service
public class EndpointLogTraceService {

    /** Nombre maximal d'entrées renvoyées dans {@code entries}. */
    public static final int MAX_ENTRIES = 200;

    /** Longueur maximale d'un message, d'une ligne de pile ou d'un nom de logger. */
    public static final int MAX_TEXT_CHARS = 2_000;

    private static final int MAX_ROOT_CAUSE_CHARS = 500;

    private final TargetHttpClient targetHttpClient;
    private final LogTailService logTailService;
    private final LogLineParser logLineParser;
    private final TraceCoordinator traceCoordinator;
    private final JsonMapper jsonMapper;

    /**
     * Creates the endpoint log trace service.
     *
     * @param targetHttpClient HTTP client to the target application
     * @param logTailService incremental log file reading
     * @param logLineParser log line analyzer
     * @param traceCoordinator exclusive lock shared with other log captures
     * @param jsonMapper Jackson mapper used to build the response
     */
    public EndpointLogTraceService(TargetHttpClient targetHttpClient, LogTailService logTailService,
            LogLineParser logLineParser, TraceCoordinator traceCoordinator, JsonMapper jsonMapper) {
        this.targetHttpClient = targetHttpClient;
        this.logTailService = logTailService;
        this.logLineParser = logLineParser;
        this.traceCoordinator = traceCoordinator;
        this.jsonMapper = jsonMapper;
    }

    private record Projection(ObjectNode node, boolean lineTruncated) {
    }

    /**
     * Calls a target endpoint and returns the log entries emitted during the call.
     *
     * @param method allowed HTTP method ({@code GET}, {@code HEAD}, {@code OPTIONS}, {@code POST})
     * @param path relative path starting with {@code /}
     * @param headersJson optional JSON object of headers
     * @param body optional body (allowed only with {@code POST})
     * @param levelFilter minimum level ({@code TRACE}, {@code DEBUG}, {@code INFO}, {@code WARN},
     *        {@code ERROR} or {@code FATAL}), or {@code null} for all levels
     * @param loggerFilter case-insensitive substring filtering logger name, or {@code null}
     * @param includeStackTrace {@code true} to include continuation lines (stack traces)
     * @return the compact JSON response of the log trace
     * @throws SpringLensException if the request, level or filter are invalid, or if the
     *         log file snapshot fails before the target call
     */
    public ObjectNode trace(String method, String path, String headersJson, String body, String levelFilter,
            String loggerFilter, Boolean includeStackTrace) {
        // Valider toutes les entrées avant de prendre le verrou ou de lire le fichier de log.
        TargetHttpClient.PreparedRequest request = targetHttpClient.prepare(method, path, headersJson, body);
        String normalizedLevel = normalizeLevelFilter(levelFilter);
        String normalizedLogger = ToolArguments.optionalFilter(loggerFilter, ToolArguments.MAX_FILTER_LENGTH);
        boolean withStack = ToolArguments.defaultBoolean(includeStackTrace, false);
        // Complete any OAuth2 browser login before taking the lock or snapshotting the log.
        targetHttpClient.prepareAuthorization(request);
        return traceCoordinator.runExclusive(
                () -> doTrace(request, path, normalizedLevel, normalizedLogger, withStack));
    }

    private ObjectNode doTrace(TargetHttpClient.PreparedRequest request, String originalPath, String levelFilter,
            String loggerFilter, boolean includeStackTrace) {
        // Validate all inputs before taking the lock or reading the log file.
        LogWindowCapture.Result capture = LogWindowCapture.capture(targetHttpClient, logTailService, request,
                LogTailService.LOG_TRACE_MAX_LINES, LogTailService.LOG_TRACE_MAX_BYTES);
        HttpCallResult call = capture.call();
        LogTailService.ReadResult read = capture.read();

        List<LogEntry> entries = read == null ? List.of()
                : logLineParser.parse(read.lines(), includeStackTrace);
        int[] counts = new int[6]; // trace, debug, info, warn, error (+fatal), other
        List<LogEntry> matched = new ArrayList<>();
        int minRank = levelFilter == null ? -1 : LogLineParser.severityRank(levelFilter);
        for (LogEntry entry : entries) {
            countLevel(entry.level(), counts);
            if (matches(entry, minRank, loggerFilter)) {
                matched.add(entry);
            }
        }

        boolean lineTruncated = false;
        ArrayNode entriesNode = jsonMapper.createArrayNode();
        int returned = Math.min(matched.size(), MAX_ENTRIES);
        for (int i = 0; i < returned; i++) {
            Projection projection = projectEntry(matched.get(i), includeStackTrace);
            lineTruncated |= projection.lineTruncated();
            entriesNode.add(projection.node());
        }

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("method", request.method());
        out.put("path", SecretMasker.maskText(originalPath));
        call.writeStatusTo(out);
        JsonNodes.putIfNotNull(out, "levelFilter", levelFilter);
        JsonNodes.putIfNotNull(out, "loggerFilter", loggerFilter);
        out.put("includeStackTrace", includeStackTrace);

        ObjectNode logNode = out.putObject("log");
        logNode.put("linesRead", read == null ? 0 : read.lines().size());
        logNode.put("truncated", read != null && read.truncated());
        putLogError(logNode, capture.logError());

        out.put("totalCount", entries.size());
        out.put("matchedCount", matched.size());
        out.put("count", returned);
        out.put("truncated", (read != null && read.truncated()) || matched.size() > MAX_ENTRIES);
        out.put("lineTruncated", lineTruncated);
        ObjectNode countsNode = out.putObject("counts");
        countsNode.put("trace", counts[0]);
        countsNode.put("debug", counts[1]);
        countsNode.put("info", counts[2]);
        countsNode.put("warn", counts[3]);
        countsNode.put("error", counts[4]);
        countsNode.put("other", counts[5]);
        out.set("entries", entriesNode);

        call.writePreviewTo(out);
        return out;
    }

        private static void putLogError(ObjectNode logNode, SpringLensException logError) {
        if (logError == null) {
            return;
        }
        ObjectNode errorNode = logNode.putObject("error");
        errorNode.put("code", logError.getCode());
        errorNode.put("message", logError.getMessage());
        if (logError.getHint() != null) {
            errorNode.put("hint", logError.getHint());
        }
    }

    private Projection projectEntry(LogEntry entry, boolean includeStackTrace) {
        ObjectNode node = jsonMapper.createObjectNode();
        boolean truncated = false;
        if (entry.timestamp() != null) {
            node.put("timestamp", SecretMasker.maskText(entry.timestamp()));
        }
        node.put("level", entry.level());
        if (entry.logger() != null) {
            String logger = ToolArguments.maskAndTruncate(entry.logger(), MAX_TEXT_CHARS);
            truncated |= exceeds(entry.logger(), MAX_TEXT_CHARS);
            node.put("logger", logger);
        }
        String message = ToolArguments.maskAndTruncate(entry.message(), MAX_TEXT_CHARS);
        truncated |= exceeds(entry.message(), MAX_TEXT_CHARS);
        node.put("message", message);
        if (includeStackTrace && !entry.stackTrace().isEmpty()) {
            ArrayNode stack = node.putArray("stackTrace");
            for (String rawLine : entry.stackTrace()) {
                String line = ToolArguments.maskAndTruncate(rawLine, MAX_TEXT_CHARS);
                truncated |= exceeds(rawLine, MAX_TEXT_CHARS);
                stack.add(line);
            }
            if (entry.stackTraceTruncated()) {
                node.put("stackTraceTruncated", true);
            }
        }
        if (includeStackTrace && entry.rootCause() != null) {
            String rootCause = ToolArguments.maskAndTruncate(entry.rootCause(), MAX_ROOT_CAUSE_CHARS);
            truncated |= exceeds(entry.rootCause(), MAX_ROOT_CAUSE_CHARS);
            node.put("rootCause", rootCause);
        }
        return new Projection(node, truncated);
    }

    private static boolean exceeds(String raw, int maxLength) {
        // Masking can shorten a secret: we measure the length after masking, before truncation.
        return SecretMasker.maskText(raw).length() > maxLength;
    }

    private static boolean matches(LogEntry entry, int minRank, String loggerFilter) {
        if (minRank >= 0) {
            int rank = LogLineParser.severityRank(entry.level());
            if (rank < minRank) {
                return false;
            }
        }
        if (loggerFilter != null) {
            if (entry.logger() == null) {
                return false;
            }
            return entry.logger().toLowerCase(Locale.ROOT).contains(loggerFilter.toLowerCase(Locale.ROOT));
        }
        return true;
    }

    private static void countLevel(String level, int[] counts) {
        switch (LogLineParser.normalizeLevel(level)) {
            case "TRACE" -> counts[0]++;
            case "DEBUG" -> counts[1]++;
            case "INFO" -> counts[2]++;
            case "WARN" -> counts[3]++;
            case "ERROR", "FATAL" -> counts[4]++;
            default -> counts[5]++;
        }
    }

    private static String normalizeLevelFilter(String levelFilter) {
        if (levelFilter == null || levelFilter.isBlank()) {
            return null;
        }
        String normalized = levelFilter.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL" -> normalized;
            default -> throw new SpringLensException(ErrorCodes.INVALID_LEVEL_FILTER,
                    "levelFilter '" + levelFilter + "' is not a valid minimum log level.",
                    "Use one of TRACE, DEBUG, INFO, WARN, ERROR or FATAL, or omit levelFilter for all levels.");
        };
    }
}
