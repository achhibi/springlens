package dev.springlens.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import static dev.springlens.json.JsonNodes.stripAnsi;

/**
 * Analyse les lignes de log de l'application cible en entrées structurées (horodatage, niveau,
 * logger, message) et regroupe les lignes de continuation (piles d'exception) avec l'entrée
 * précédente.
 *
 * <p>Formats reconnus : le format par défaut de Spring Boot / Logback
 * ({@code 2026-01-15T10:20:30.123Z DEBUG 1234 --- [app] [thread] c.e.OrderService : message}), les
 * lignes commençant par le niveau ({@code DEBUG [thread] com.example.Service : message}) et les
 * lignes {@code NIVEAU logger - message}. Une ligne sans en-tête reconnaissable devient une entrée
 * de niveau {@code OTHER}. Les séquences ANSI sont retirées.</p>
 *
 * <p>Ce parseur ne masque rien : le masquage des secrets est appliqué par les services au moment
 * de projeter les entrées, avant troncature et avant retour au client MCP.</p>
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
     * Crée un parseur de lignes de log sans état.
     */
    public LogLineParser() {
    }

    /**
     * Entrée de log structurée.
     *
     * @param timestamp horodatage brut, ou {@code null} si absent
     * @param level niveau normalisé en majuscules ({@code TRACE}, {@code DEBUG}, {@code INFO},
     *        {@code WARN}, {@code ERROR}, {@code FATAL}) ou {@code OTHER}
     * @param logger nom du logger, ou {@code null} si absent
     * @param message message principal de l'entrée (première ligne)
     * @param stackTrace lignes de continuation conservées (vide si {@code includeStackTrace=false})
     * @param stackTraceTruncated {@code true} si la pile dépassait {@link #MAX_STACK_LINES}
     * @param rootCause cause racine détectée ({@code Caused by:} le plus profond ou en-tête
     *        d'exception), ou {@code null}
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
     * Analyse les lignes fournies.
     *
     * @param lines lignes de log, éventuellement {@code null}
     * @param includeStackTrace {@code true} pour conserver les lignes de continuation (piles)
     * @return les entrées dans l'ordre du fichier, jamais {@code null}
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
            // Ligne sans en-tête reconnaissable : entrée autonome de niveau OTHER.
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
     * Normalise un niveau de log en majuscules.
     *
     * @param level niveau brut, éventuellement {@code null}
     * @return le niveau en majuscules, ou {@code OTHER} si absent
     */
    public static String normalizeLevel(String level) {
        if (level == null || level.isBlank()) {
            return "OTHER";
        }
        return level.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Retourne un rang de gravité pour un niveau : {@code TRACE=0}, {@code DEBUG=1},
     * {@code INFO=2}, {@code WARN=3}, {@code ERROR=4}, {@code FATAL=4}, {@code OTHER=-1}.
     *
     * @param level niveau brut
     * @return le rang de gravité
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
