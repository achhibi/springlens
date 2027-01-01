package dev.springlens.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import dev.springlens.json.JsonNodes;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Extrait les requêtes SQL des nouvelles lignes de log de l'application cible.
 *
 * <p>Formats reconnus :</p>
 * <ul>
 *   <li>Hibernate {@code org.hibernate.SQL} en DEBUG/TRACE, sur une ligne ou joliment formaté sur
 *       plusieurs lignes (les lignes de continuation n'ont pas d'en-tête de log), et préfixe
 *       historique {@code Hibernate:} ;</li>
 *   <li>Hibernate {@code org.hibernate.SQL_SLOW} ({@code Slow query took N milliseconds [sql]}) ;</li>
 *   <li>datasource-proxy / datasource-observability {@code Query:["..."]} (les lignes
 *       {@code Params:[...]} sont ignorées), avec ou sans horodatage en préfixe ;</li>
 *   <li>Spring {@code JdbcTemplate} : {@code Executing prepared SQL statement [sql]} et
 *       {@code Executing SQL statement [sql]}.</li>
 * </ul>
 *
 * <p>Le bruit — lignes de binding de paramètres {@code org.hibernate.orm.jdbc.bind},
 * {@code Params:}, {@code Name:}, {@code Time:} — est ignoré. Le SQL retourné est toujours
 * normalisé par {@link SqlNormalizer} : aucun littéral de valeur ne ressort.</p>
 */
@Component
public class SqlLogParser {

    private static final int MAX_SQL_BUFFER_CHARS = 16_384;

    private static final Pattern TIMESTAMP_LEVEL = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}[.,]\\d+(?:Z|[+-]\\d{2}:?\\d{2})?)\\s+"
                    + "(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\s+(.*)$");
    private static final Pattern LEVEL_BRACKET_LOGGER = Pattern.compile(
            "^(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\s+\\[[^\\]]*]\\s+([A-Za-z_$][\\w.$]*)\\s*(?::|-)\\s?(.*)$");
    private static final Pattern PID_PREFIX = Pattern.compile("^\\d+\\s+---\\s+");
    private static final Pattern LOGGER_MESSAGE = Pattern.compile(
            "^([A-Za-z_$][\\w.$]*)\\s*(?::|-)\\s?(.*)$", Pattern.DOTALL);

    private static final String HIBERNATE_LEGACY = "Hibernate: ";
    private static final String EXEC_PREPARED = "Executing prepared SQL statement [";
    private static final String EXEC_SQL = "Executing SQL statement [";
    private static final String SLOW_QUERY = "Slow query took";
    private static final String QUERY_MARKER = "Query:[";

    private final JsonMapper jsonMapper;

    /**
     * Crée le parseur de logs SQL.
     *
     * @param jsonMapper mapper Jackson pour décoder les tableaux JSON de datasource-proxy
     */
    public SqlLogParser(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    private record LogEvent(String level, String logger, String message) {
    }

    /**
     * Analyse les lignes fournies et retourne le SQL normalisé de chaque requête détectée, dans
     * l'ordre du log et avec les doublons conservés (nécessaire au comptage N+1).
     *
     * @param lines lignes de log (éventuellement {@code null})
     * @return la liste des SQL normalisés, jamais {@code null}
     */
    public List<String> parse(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>();
        StringBuilder hibernateBuffer = null;
        for (String rawLine : lines) {
            if (rawLine == null) {
                continue;
            }
            String line = JsonNodes.stripAnsi(rawLine);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.isBlank()) {
                continue;
            }

            LogEvent event = parseEvent(line);
            if (event != null) {
                // Tout nouvel événement de log termine une éventuelle requête Hibernate multi-lignes en cours.
                hibernateBuffer = flush(hibernateBuffer, normalized);
                hibernateBuffer = handleEvent(event, normalized, hibernateBuffer);
                continue;
            }

            // Ligne de continuation (sans horodatage ni en-tête de log).
            String trimmed = line.trim();
            if (trimmed.startsWith(HIBERNATE_LEGACY)) {
                hibernateBuffer = flush(hibernateBuffer, normalized);
                hibernateBuffer = appendSql(hibernateBuffer, trimmed.substring(HIBERNATE_LEGACY.length()).trim());
                continue;
            }
            if (trimmed.contains(QUERY_MARKER)) {
                hibernateBuffer = flush(hibernateBuffer, normalized);
                emitDataSourceProxyQueries(trimmed, normalized);
                continue;
            }
            if (trimmed.contains(EXEC_PREPARED) || trimmed.contains(EXEC_SQL)) {
                hibernateBuffer = flush(hibernateBuffer, normalized);
                emitJdbcTemplate(trimmed, normalized);
                continue;
            }
            if (trimmed.contains(SLOW_QUERY)) {
                hibernateBuffer = flush(hibernateBuffer, normalized);
                emitSlowQuery(trimmed, normalized);
                continue;
            }
            if (hibernateBuffer != null) {
                if (looksLikeStackTrace(trimmed)) {
                    hibernateBuffer = flush(hibernateBuffer, normalized);
                }
                else {
                    hibernateBuffer = appendSql(hibernateBuffer, trimmed);
                }
            }
        }
        flush(hibernateBuffer, normalized);
        return List.copyOf(normalized);
    }

    private StringBuilder handleEvent(LogEvent event, List<String> normalized, StringBuilder buffer) {
        String message = event.message() == null ? "" : event.message();
        String logger = event.logger() == null ? "" : event.logger();
        String loggerLower = logger.toLowerCase(Locale.ROOT);

        // Logger des requêtes lentes Hibernate.
        if (message.contains(SLOW_QUERY) || loggerLower.endsWith("sql_slow")) {
            emitSlowQuery(message, normalized);
            return buffer;
        }
        // datasource-proxy : les lignes d'en-tête Name:/Time:/... sont ignorées, Query:["..."] est analysé.
        if (message.contains(QUERY_MARKER)) {
            emitDataSourceProxyQueries(message, normalized);
            return buffer;
        }
        // JdbcTemplate.
        if (message.contains(EXEC_PREPARED) || message.contains(EXEC_SQL)) {
            emitJdbcTemplate(message, normalized);
            return buffer;
        }
        // Lignes historiques "Hibernate: ...", avec ou sans en-tête de log classique.
        int legacyIndex = message.indexOf(HIBERNATE_LEGACY);
        if (legacyIndex >= 0 && legacyIndex <= 1) {
            return appendSql(buffer, message.substring(legacyIndex + HIBERNATE_LEGACY.length()).trim());
        }
        // Logger SQL Hibernate (nom complet ou abrégé).
        if (isHibernateSqlLogger(logger)) {
            String sql = message.trim();
            if (sql.startsWith(":")) {
                sql = sql.substring(1).trim();
            }
            if (sql.isEmpty()) {
                // Le SQL joliment formaté peut commencer sur la ligne suivant l'en-tête du logger.
                return buffer == null ? new StringBuilder() : buffer;
            }
            return appendSql(buffer, sql);
        }
        // Tout le reste (paramètres de binding, logs applicatifs, ...) est du bruit.
        return buffer;
    }

    private LogEvent parseEvent(String line) {
        Matcher matcher = TIMESTAMP_LEVEL.matcher(line);
        if (matcher.matches()) {
            String level = matcher.group(2);
            String rest = matcher.group(3).trim();
            rest = PID_PREFIX.matcher(rest).replaceFirst("");
            // Retire les préfixes de style Spring Boot [application] / [thread].
            while (rest.startsWith("[")) {
                int close = rest.indexOf(']');
                if (close < 0) {
                    break;
                }
                rest = rest.substring(close + 1).trim();
            }
            Matcher loggerMatcher = LOGGER_MESSAGE.matcher(rest);
            if (loggerMatcher.matches()) {
                return new LogEvent(level, loggerMatcher.group(1), loggerMatcher.group(2));
            }
            return new LogEvent(level, "", rest);
        }
        Matcher levelFirst = LEVEL_BRACKET_LOGGER.matcher(line);
        if (levelFirst.matches()) {
            return new LogEvent(levelFirst.group(1), levelFirst.group(2), levelFirst.group(3));
        }
        return null;
    }

    private static boolean isHibernateSqlLogger(String logger) {
        String lower = logger.toLowerCase(Locale.ROOT);
        return lower.equals("org.hibernate.sql") || lower.equals("o.h.sql") || lower.equals("sql")
                || lower.endsWith(".hibernate.sql") || (lower.contains("hibernate") && lower.endsWith(".sql"));
    }

    private static boolean looksLikeStackTrace(String trimmed) {
        return trimmed.startsWith("at ") || trimmed.startsWith("Caused by:") || trimmed.startsWith("Suppressed:")
                || trimmed.startsWith("... ");
    }

    private static StringBuilder appendSql(StringBuilder buffer, String sqlPart) {
        if (sqlPart == null || sqlPart.isEmpty()) {
            return buffer;
        }
        if (buffer == null) {
            buffer = new StringBuilder();
        }
        if (buffer.length() >= MAX_SQL_BUFFER_CHARS) {
            return buffer;
        }
        if (buffer.length() > 0) {
            buffer.append(' ');
        }
        int remaining = MAX_SQL_BUFFER_CHARS - buffer.length();
        buffer.append(sqlPart, 0, Math.min(sqlPart.length(), remaining));
        return buffer;
    }

    private static StringBuilder flush(StringBuilder buffer, List<String> normalized) {
        if (buffer == null) {
            return null;
        }
        String raw = buffer.toString().trim();
        if (!raw.isEmpty()) {
            String normalizedSql = SqlNormalizer.normalize(raw);
            if (!normalizedSql.isEmpty()) {
                normalized.add(normalizedSql);
            }
        }
        return null;
    }

    private void emitJdbcTemplate(String message, List<String> normalized) {
        String marker = message.contains(EXEC_PREPARED) ? EXEC_PREPARED : EXEC_SQL;
        int start = message.indexOf(marker);
        if (start < 0) {
            return;
        }
        start += marker.length();
        int end = message.lastIndexOf(']');
        if (end <= start) {
            return;
        }
        emitRaw(message.substring(start, end), normalized);
    }

    private void emitSlowQuery(String message, List<String> normalized) {
        int start = message.indexOf('[');
        int end = message.lastIndexOf(']');
        if (start >= 0 && end > start) {
            emitRaw(message.substring(start + 1, end), normalized);
        }
    }

    private void emitDataSourceProxyQueries(String message, List<String> normalized) {
        int marker = message.indexOf("Query:[");
        if (marker < 0) {
            return;
        }
        int arrayStart = message.indexOf('[', marker);
        int arrayEnd = findJsonArrayEnd(message, arrayStart);
        if (arrayEnd < 0) {
            return;
        }
        String jsonArray = message.substring(arrayStart, arrayEnd + 1);
        try {
            JsonNode node = jsonMapper.readTree(jsonArray);
            if (node != null && node.isArray()) {
                for (JsonNode element : node) {
                    if (element != null && element.isString()) {
                        emitRaw(element.stringValue(), normalized);
                    }
                }
            }
        }
        catch (JacksonException ex) {
            // Payload datasource-proxy mal formé : ignoré plutôt que d'émettre un SQL partiel.
        }
    }

    private static int findJsonArrayEnd(String text, int arrayStart) {
        if (arrayStart < 0 || arrayStart >= text.length() || text.charAt(arrayStart) != '[') {
            return -1;
        }
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = arrayStart; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                }
                else if (ch == '\\') {
                    escaped = true;
                }
                else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
            }
            else if (ch == '[') {
                depth++;
            }
            else if (ch == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static void emitRaw(String raw, List<String> normalized) {
        if (raw == null) {
            return;
        }
        String candidate = raw.trim();
        if (candidate.isEmpty()) {
            return;
        }
        String normalizedSql = SqlNormalizer.normalize(candidate);
        if (!normalizedSql.isEmpty()) {
            normalized.add(normalizedSql);
        }
    }
}
