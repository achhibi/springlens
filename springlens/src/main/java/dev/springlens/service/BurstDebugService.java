package dev.springlens.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.LoggerLevels;
import dev.springlens.client.TargetHttpClient;
import dev.springlens.security.SecretMasker;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static dev.springlens.json.JsonNodes.putNullableText;

/**
 * Implements the {@code debug_burst} tool: temporarily raises a logger to {@code DEBUG} or
 * {@code TRACE}, calls a target endpoint, captures at most
 * {@link LogTailService#DEBUG_MAX_LINES} new log lines, then always restores
 * the original configured level in a {@code finally} block (including when it was
 * {@code null}, meaning inherited).
 *
 * <p>Guaranteed sequence: input and query validation → exclusive lock → read original levels →
 * arm restoration → change level → log snapshot → HTTP call → read new lines → {@code finally}
 * restoration + verification by {@code GET} (maximum 2 attempts). A definitive restoration failure
 * is logged as {@code ERROR} on stderr and exposed via {@code levelRestored=false} and {@code restoreError}
 * without masking other results.</p>
 */
@Service
public class BurstDebugService {

    private static final Logger log = LoggerFactory.getLogger(BurstDebugService.class);

    /** Maximum length of each returned log line. */
    public static final int MAX_LINE_CHARS = 2_000;

    /** Maximum number of log level restoration attempts. */
    public static final int MAX_RESTORE_ATTEMPTS = 2;

    private static final int MAX_LOGGER_NAME_LENGTH = 255;

    private final ActuatorClient actuatorClient;
    private final TargetHttpClient targetHttpClient;
    private final LogTailService logTailService;
    private final TraceCoordinator traceCoordinator;
    private final JsonMapper jsonMapper;

/**
 * Creates a targeted log capture service.
 *
 * @param actuatorClient Actuator client for reading/modifying logger levels
 * @param targetHttpClient HTTP client to the target endpoint
 * @param logTailService incremental log file reading
 * @param traceCoordinator exclusive lock shared with {@code trace_endpoint_sql}
 * @param jsonMapper Jackson mapper used to build the response
 */
    public BurstDebugService(ActuatorClient actuatorClient, TargetHttpClient targetHttpClient,
            LogTailService logTailService, TraceCoordinator traceCoordinator, JsonMapper jsonMapper) {
        this.actuatorClient = actuatorClient;
        this.targetHttpClient = targetHttpClient;
        this.logTailService = logTailService;
        this.traceCoordinator = traceCoordinator;
        this.jsonMapper = jsonMapper;
    }

    private record RestoreOutcome(boolean success, int attempts, String error) {
    }

/**
 * Temporarily raises a logger, calls an endpoint and returns captured log lines
 * along with the restoration state of the original level.
 *
 * @param loggerName logger to raise (non-empty, no invalid characters)
 * @param level temporary level: {@code DEBUG} or {@code TRACE} only
 * @param method HTTP method ({@code GET}, {@code HEAD}, {@code OPTIONS} or {@code POST})
 * @param path relative path starting with {@code /}
 * @param headersJson optional JSON object of headers
 * @return the compact JSON burst response
 * @throws SpringLensException if the logger name, level or query are invalid, or
 *         if the initial logger level read fails (no modification was then made)
 */
    public ObjectNode debugBurst(String loggerName, String level, String method, String path, String headersJson) {
        String validLoggerName = validateLoggerName(loggerName);
        String requestedLevel = validateRequestedLevel(level);
        // Validate the target call before modifying any logger level.
        TargetHttpClient.PreparedRequest request = targetHttpClient.prepare(method, path, headersJson, null);
        // Complete any OAuth2 browser login before taking the lock or changing a logger level.
        // The prepared tokens are reused inside the lock so no refresh or browser flow can occur there.
        targetHttpClient.prepareAuthorization(request);
        actuatorClient.prepareAuthorization();
        try {
            return traceCoordinator.runExclusive(() -> doBurst(validLoggerName, requestedLevel, request, path));
        }
        finally {
            actuatorClient.clearPreparedAuthorization();
        }
    }

    private ObjectNode doBurst(String loggerName, String requestedLevel, TargetHttpClient.PreparedRequest request,
            String originalPath) {
        // Initial GET: if it fails, no modification was made and the tool returns an error.
        LoggerLevels original = actuatorClient.getLoggerLevels(loggerName);
        String originalConfigured = normalizeLevel(original.configuredLevel());
        String originalEffective = normalizeLevel(original.effectiveLevel());

        SpringLensException failure = null;
        HttpCallResult call = null;
        LogTailService.ReadResult read = null;
        RestoreOutcome restoreOutcome = null;
        boolean restoreArmed = false;

        try {
            // Arm restoration BEFORE the POST: even an interrupted POST may have changed the server state.
            restoreArmed = true;
            actuatorClient.setLoggerLevel(loggerName, requestedLevel);

            LogTailService.LogSnapshot snapshot = logTailService.snapshot();
            call = targetHttpClient.execute(request);
            logTailService.settle();
            read = logTailService.readNew(snapshot, LogTailService.DEBUG_MAX_LINES, LogTailService.DEBUG_MAX_BYTES);
        }
        catch (SpringLensException ex) {
            failure = ex;
        }
        finally {
            if (restoreArmed) {
                restoreOutcome = restoreLogger(loggerName, originalConfigured);
            }
        }

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("loggerName", loggerName);
        out.put("requestedLevel", requestedLevel);
        putNullableText(out, "originalConfiguredLevel", originalConfigured);
        putNullableText(out, "originalEffectiveLevel", originalEffective);
        out.put("method", request.method());
        out.put("path", SecretMasker.maskText(originalPath));
        if (call != null) {
            call.writeStatusTo(out);
        }
        else {
            out.putNull("httpStatus");
        }

        boolean lineTruncated = false;
        List<String> lines = new ArrayList<>();
        if (read != null) {
            for (String line : read.lines()) {
                String masked = SecretMasker.maskText(line);
                if (masked.length() > MAX_LINE_CHARS) {
                    masked = masked.substring(0, MAX_LINE_CHARS);
                    lineTruncated = true;
                }
                lines.add(masked);
            }
        }
        out.put("lineCount", lines.size());
        out.put("truncated", read != null && read.truncated());
        out.put("lineTruncated", lineTruncated);
        ArrayNode linesNode = out.putArray("lines");
        lines.forEach(linesNode::add);

        if (restoreOutcome != null) {
            out.put("levelRestored", restoreOutcome.success());
            out.put("restoreAttempts", restoreOutcome.attempts());
            if (restoreOutcome.error() != null) {
                out.put("restoreError", SecretMasker.maskText(restoreOutcome.error()));
            }
        }
        else {
            out.put("levelRestored", false);
            out.put("restoreAttempts", 0);
        }

        if (failure != null) {
            out.put("error", failure.getCode());
            out.put("message", SecretMasker.maskText(failure.getMessage()));
            if (failure.getHint() != null) {
                out.put("hint", SecretMasker.maskText(failure.getHint()));
            }
        }
        return out;
    }

/**
 * Restores the exact original {@code configuredLevel} (which may be {@code null}) and verifies
 * it via a {@code GET}. A retry is performed; a definitive failure is logged as {@code ERROR}
 * (stderr) and reported via {@code levelRestored=false} and {@code restoreError}.
 */
    private RestoreOutcome restoreLogger(String loggerName, String originalConfigured) {
        String lastError = null;
        for (int attempt = 1; attempt <= MAX_RESTORE_ATTEMPTS; attempt++) {
            try {
                actuatorClient.setLoggerLevel(loggerName, originalConfigured);
                LoggerLevels after = actuatorClient.getLoggerLevels(loggerName);
                if (sameLevel(after.configuredLevel(), originalConfigured)) {
                    return new RestoreOutcome(true, attempt, null);
                }
                lastError = "Configured level after restore is '" + after.configuredLevel()
                        + "' but the original configured level was '" + originalConfigured + "'.";
            }
            catch (Exception ex) {
                lastError = ex instanceof SpringLensException sle
                        ? sle.getCode() + ": " + sle.getMessage()
                        : ex.getClass().getSimpleName() + ": " + ex.getMessage();
            }
        }
        log.error("CRITICAL: failed to restore logger '{}' to original configuredLevel={} after {} attempts: {}",
                loggerName, originalConfigured, MAX_RESTORE_ATTEMPTS, SecretMasker.maskText(lastError));
        return new RestoreOutcome(false, MAX_RESTORE_ATTEMPTS, lastError);
    }

    private static boolean sameLevel(String left, String right) {
        String a = normalizeLevel(left);
        String b = normalizeLevel(right);
        return a == null ? b == null : a.equals(b);
    }

    private static String normalizeLevel(String level) {
        if (level == null || level.isBlank()) {
            return null;
        }
        return level.trim().toUpperCase(Locale.ROOT);
    }

    private static String validateLoggerName(String loggerName) {
        if (loggerName == null || loggerName.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_LOGGER_NAME, "loggerName is required.",
                    "Pass a logger name such as com.example.OrderService.");
        }
        String trimmed = loggerName.trim();
        if (trimmed.length() > MAX_LOGGER_NAME_LENGTH) {
            throw new SpringLensException(ErrorCodes.INVALID_LOGGER_NAME,
                    "loggerName exceeds " + MAX_LOGGER_NAME_LENGTH + " characters.");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch) || ch == '/' || ch == '\\' || ch == '?'
                    || ch == '#' || ch == '%') {
                throw new SpringLensException(ErrorCodes.INVALID_LOGGER_NAME,
                        "loggerName contains characters that are not valid in a logger name.");
            }
        }
        return trimmed;
    }

    private static String validateRequestedLevel(String level) {
        if (level == null || level.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_LOG_LEVEL, "level is required and must be DEBUG or TRACE.",
                    "debug_burst only accepts DEBUG or TRACE.");
        }
        String normalized = level.trim().toUpperCase(Locale.ROOT);
        if (!normalized.equals("DEBUG") && !normalized.equals("TRACE")) {
            throw new SpringLensException(ErrorCodes.INVALID_LOG_LEVEL,
                    "Level '" + level + "' is not allowed for debug_burst; only DEBUG or TRACE are accepted.",
                    "debug_burst only raises verbosity to DEBUG or TRACE and restores the original level afterwards.");
        }
        return normalized;
    }

}
