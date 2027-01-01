package dev.springlens.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import static dev.springlens.json.JsonNodes.stripAnsi;

/**
 * Parses log lines from the target application into structured entries (timestamp, level,
 * logger, message) and groups continuation lines (exception stacks) with the preceding entry.
 *
 * <p>Recognized formats: the default Spring Boot / Logback format
 * ({@code 2026-01-15T10:20:30.123Z DEBUG 1234 --- [app] [thread] c.e.OrderService : message}),
 * lines starting with level ({@code DEBUG [thread] com.example.Service : message}), and
 * {@code LEVEL logger - message} lines. A line without a recognizable header becomes an
 * entry of level {@code OTHER}. ANSI sequences are removed.</p>
 *
 * <p>This parser does not mask anything: secret masking is applied by services when
 * projecting entries, before truncation and before return to the MCP client.</p>
 */
@Component
public class LogLineParser {

    /** Nombre maximal de lignes de pile conservées par entrée. */
    public static final int MAX_STACK_LINES = 40;

    private static final Pattern TIMESTAMP_LEVEL = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}[.,]\\d+(?:Z|[+-]\\d{2}:?\\d{2})?)\\s+"
                    + "(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\s+(.*)$");
    private static final Pattern LEVEL_BRACKET_LOGGER = Pattern.compile(
            "^(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\s+\\[[^\\]]*]\\s+([A-Za-z_$][\\w.$]*)\\s*(?::|-)\\s?(.*)$");
    private static final Pattern LEVEL_LOGGER = Pattern.compile(
            "^(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\s+([A-Za-z_$][\\w.$]*)\\s*(?::|-)\\s?(.*)$");
    private static final Pattern PID_PREFIX = Pattern.compile("^\\d+\\s+---\\s+");
    private static final Pattern LOGGER_MESSAGE = Pattern.compile(
            "^([A-Za-z_$][\\w.$]*)\\s*(?::|-)\\s?(.*)$", Pattern.DOTALL);
    private static final Pattern EXCEPTION_HEADER = Pattern.compile(
            "^[A-Za-z_$][\\w.$]*(?:Exception|Error|Throwable)(?::.*)?$");

    /**
     * Creates a stateless log line parser.
     */
    public LogLineParser() {
    }

    /**
     * Structured log entry.
     *
     * @param timestamp raw timestamp, or {@code null} if absent
     * @param level normalized uppercase level ({@code TRACE}, {@code DEBUG}, {@code INFO},
     *        {@code WARN}, {@code ERROR}, {@code FATAL}) or {@code OTHER}
     * @param logger logger name, or {@code null} if absent
     * @param message main message of the entry (first line)
     * @param stackTrace continuation lines retained (empty if {@code includeStackTrace=false})
     * @param stackTraceTruncated {@code true} if the stack exceeded {@link #MAX_STACK_LINES}
     * @param rootCause detected root cause (deepest {@code Caused by:} or exception header),
     *        or {@code null}
     */
    public record LogEntry(String timestamp, String level, String logger, String message,
            List<String> stackTrace, boolean stackTraceTruncated, String rootCause) {
    }

    private static final class Builder {
        final String timestamp;
        final String level;
        final String logger;
        final String message;
        final boolean header;
        final List<String> stackTrace = new ArrayList<>();
        boolean stackTraceTruncated;
        String rootCause;

        Builder(String timestamp, String level, String logger, String message, boolean header) {
            this.timestamp = timestamp;
            this.level = level;
            this.logger = logger;
            this.message = message;
            this.header = header;
        }

        void addContinuation(String line) {
            String trimmed = line.trim();
            if (stackTrace.size() < MAX_STACK_LINES) {
                stackTrace.add(line);
            }
            else {
                stackTraceTruncated = true;
            }
            if (trimmed.startsWith("Caused by:")) {
                rootCause = trimmed.substring("Caused by:".length()).trim();
            }
            else if (rootCause == null && EXCEPTION_HEADER.matcher(trimmed).matches()) {
                rootCause = trimmed;
            }
        }

        LogEntry build() {
            return new LogEntry(timestamp, level, logger, message, List.copyOf(stackTrace),
                    stackTraceTruncated, rootCause);
        }
    }

    /**
     * Parses the provided lines.
     *
     * @param lines log lines, possibly {@code null}
     * @param includeStackTrace {@code true} to retain continuation lines (stacks)
     * @return the entries in file order, never {@code null}
     */
    public List<LogEntry> parse(List<String> lines, boolean includeStackTrace) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<LogEntry> entries = new ArrayList<>();
        Builder current = null;
        for (String rawLine : lines) {
            if (rawLine == null) {
                continue;
            }
            String line = stripAnsi(rawLine);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            LogEntry parsed = parseHeader(line);
            if (parsed != null) {
                if (current != null) {
                    entries.add(current.build());
                }
                current = new Builder(parsed.timestamp(), parsed.level(), parsed.logger(), parsed.message(), true);
                continue;
            }
            if (line.isBlank()) {
                continue;
            }
            if (current != null && current.header && isContinuationLine(line)) {
                if (includeStackTrace) {
                    current.addContinuation(line);
                }
                continue;
            }
            if (current != null) {
                entries.add(current.build());
            }
            // Line without recognizable header: standalone OTHER level entry.
            current = new Builder(null, "OTHER", null, line, false);
        }
        if (current != null) {
            entries.add(current.build());
        }
        return List.copyOf(entries);
    }

    private static LogEntry parseHeader(String line) {
        Matcher timestamped = TIMESTAMP_LEVEL.matcher(line);
        if (timestamped.matches()) {
            String timestamp = timestamped.group(1);
            String level = timestamped.group(2);
            String rest = timestamped.group(3).trim();
            rest = PID_PREFIX.matcher(rest).replaceFirst("");
            while (rest.startsWith("[")) {
                int close = rest.indexOf(']');
                if (close < 0) {
                    break;
                }
                rest = rest.substring(close + 1).trim();
            }
            Matcher loggerMatcher = LOGGER_MESSAGE.matcher(rest);
            if (loggerMatcher.matches()) {
                return new LogEntry(timestamp, level, loggerMatcher.group(1), loggerMatcher.group(2), List.of(), false, null);
            }
            return new LogEntry(timestamp, level, null, rest, List.of(), false, null);
        }
        Matcher bracket = LEVEL_BRACKET_LOGGER.matcher(line);
        if (bracket.matches()) {
            return new LogEntry(null, bracket.group(1), bracket.group(2), bracket.group(3), List.of(), false, null);
        }
        Matcher levelFirst = LEVEL_LOGGER.matcher(line);
        if (levelFirst.matches()) {
            return new LogEntry(null, levelFirst.group(1), levelFirst.group(2), levelFirst.group(3), List.of(), false, null);
        }
        return null;
    }

    private static boolean isContinuationLine(String line) {
        if (line.isEmpty()) {
            return false;
        }
        if (Character.isWhitespace(line.charAt(0))) {
            return true;
        }
        String trimmed = line.trim();
        if (trimmed.startsWith("at ") || trimmed.startsWith("Caused by:") || trimmed.startsWith("Suppressed:")
                || trimmed.matches("\\.\\.\\. \\d+ more")) {
            return true;
        }
        return EXCEPTION_HEADER.matcher(trimmed).matches();
    }

    /**
     * Normalizes a log level to uppercase.
     *
     * @param level raw level, possibly {@code null}
     * @return the level in uppercase, or {@code OTHER} if missing
     */
    public static String normalizeLevel(String level) {
        if (level == null || level.isBlank()) {
            return "OTHER";
        }
        return level.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Returns a severity rank for a level: {@code TRACE=0}, {@code DEBUG=1},
     * {@code INFO=2}, {@code WARN=3}, {@code ERROR=4}, {@code FATAL=4}, {@code OTHER=-1}.
     *
     * @param level raw level
     * @return the severity rank
     */
    public static int severityRank(String level) {
        return switch (normalizeLevel(level)) {
            case "TRACE" -> 0;
            case "DEBUG" -> 1;
            case "INFO" -> 2;
            case "WARN" -> 3;
            case "ERROR", "FATAL" -> 4;
            default -> -1;
        };
    }
}
