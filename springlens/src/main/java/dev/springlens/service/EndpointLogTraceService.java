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
 * Implémente l'outil {@code trace_endpoint_logs} : appelle un endpoint de l'application cible et
 * retourne les lignes de log émises pendant l'appel, filtrées par niveau minimal et/ou nom de
 * logger, sans modifier aucun niveau de log.
 *
 * <p>Le déroulé est identique à {@code trace_endpoint_sql} : validation complète de la requête,
 * verrou exclusif {@link TraceCoordinator}, snapshot du fichier de log avant l'appel, appel HTTP,
 * attente de vidage puis lecture des seules lignes ajoutées (plafonnées par
 * {@link LogTailService#LOG_TRACE_MAX_LINES} et {@link LogTailService#LOG_TRACE_MAX_BYTES}). Les
 * lignes sont ensuite analysées par {@link LogLineParser}, filtrées sur leurs métadonnées
 * (niveau, logger), masquées par {@link SecretMasker} et tronquées avant retour. Un maximum de
 * {@value #MAX_ENTRIES} entrées est renvoyé.</p>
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
     * Crée le service de trace des logs d'un endpoint.
     *
     * @param targetHttpClient client HTTP vers l'application cible
     * @param logTailService lecture incrémentale du fichier de log
     * @param logLineParser analyseur des lignes de log
     * @param traceCoordinator verrou exclusif partagé avec les autres captures de log
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse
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
     * Appelle un endpoint de la cible et retourne les entrées de log émises pendant l'appel.
     *
     * @param method méthode HTTP autorisée ({@code GET}, {@code HEAD}, {@code OPTIONS}, {@code POST})
     * @param path chemin relatif commençant par {@code /}
     * @param headersJson objet JSON optionnel de headers
     * @param body corps optionnel (autorisé uniquement avec {@code POST})
     * @param levelFilter niveau minimal ({@code TRACE}, {@code DEBUG}, {@code INFO}, {@code WARN},
     *        {@code ERROR} ou {@code FATAL}), ou {@code null} pour tous les niveaux
     * @param loggerFilter sous-chaîne insensible à la casse filtrant le nom du logger, ou {@code null}
     * @param includeStackTrace {@code true} pour inclure les lignes de continuation (piles)
     * @return la réponse JSON compacte de la trace de logs
     * @throws SpringLensException si la requête, le niveau ou le filtre sont invalides, ou si le
     *         snapshot du fichier de log échoue avant l'appel cible
     */
    public ObjectNode trace(String method, String path, String headersJson, String body, String levelFilter,
            String loggerFilter, Boolean includeStackTrace) {
        // Valider toutes les entrées avant de prendre le verrou ou de lire le fichier de log.
        TargetHttpClient.PreparedRequest request = targetHttpClient.prepare(method, path, headersJson, body);
        String normalizedLevel = normalizeLevelFilter(levelFilter);
        String normalizedLogger = ToolArguments.optionalFilter(loggerFilter, ToolArguments.MAX_FILTER_LENGTH);
        boolean withStack = ToolArguments.defaultBoolean(includeStackTrace, false);
        return traceCoordinator.runExclusive(
                () -> doTrace(request, path, normalizedLevel, normalizedLogger, withStack));
    }

    private ObjectNode doTrace(TargetHttpClient.PreparedRequest request, String originalPath, String levelFilter,
            String loggerFilter, boolean includeStackTrace) {
        LogWindowCapture.Result capture = LogWindowCapture.capture(targetHttpClient, logTailService, request,
                LogTailService.LOG_TRACE_MAX_LINES, LogTailService.LOG_TRACE_MAX_BYTES);
        HttpCallResult call = capture.call();
        LogTailService.ReadResult read = capture.read();

        List<LogEntry> entries = read == null ? List.of()
                : logLineParser.parse(read.lines(), includeStackTrace);
        int[] counts = new int[6]; // trace, debug, info, warn, error(+fatal), other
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
        // Le masquage peut raccourcir un secret : on mesure la longueur après masquage, avant troncature.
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
