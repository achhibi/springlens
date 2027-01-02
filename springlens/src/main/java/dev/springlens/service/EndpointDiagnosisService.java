package dev.springlens.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import dev.springlens.SpringLensException;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.TargetHttpClient;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.LogLineParser.LogEntry;
import dev.springlens.service.NPlusOneDetector.Alert;
import dev.springlens.service.NPlusOneDetector.QueryCount;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implémente l'outil {@code diagnose_endpoint} : synthèse en un seul appel HTTP et une seule
 * fenêtre de log du statut, de la durée, du SQL normalisé (avec alertes N+1), des avertissements
 * et erreurs de log (avec causes racines d'exceptions) et de l'aperçu masqué de la réponse.
 *
 * <p>Le service ne modifie aucun niveau de logger. La requête est validée avant toute prise de
 * verrou ; si {@code includeSql} et {@code includeLogs} sont tous deux faux, aucun fichier de log
 * n'est ouvert. Sinon, le snapshot du log est pris avant l'appel et une erreur de lecture après
 * l'appel est exposée dans {@code log.error} sans masquer le résultat HTTP.</p>
 */
@Service
public class EndpointDiagnosisService {

    /** Nombre maximal d'événements WARN/ERROR renvoyés. */
    public static final int MAX_EVENTS = 50;

    /** Nombre maximal de causes racines distinctes renvoyées. */
    public static final int MAX_ROOT_CAUSES = 20;

    /** Longueur maximale d'un texte de log renvoyé. */
    public static final int MAX_TEXT_CHARS = 2_000;

    /** Longueur maximale d'une cause racine détaillée dans un événement. */
    public static final int MAX_ROOT_CAUSE_CHARS = 500;

    /** Longueur maximale d'un résumé de cause racine dans {@code logs.rootCauses}. */
    public static final int MAX_ROOT_CAUSE_SUMMARY_CHARS = 300;

    private final TargetHttpClient targetHttpClient;
    private final LogTailService logTailService;
    private final LogLineParser logLineParser;
    private final SqlLogParser sqlLogParser;
    private final TraceCoordinator traceCoordinator;
    private final JsonMapper jsonMapper;

    /**
     * Crée le service de diagnostic d'endpoint.
     *
     * @param targetHttpClient client HTTP cible
     * @param logTailService lecture incrémentale du fichier de log
     * @param logLineParser analyseur des lignes de log
     * @param sqlLogParser extraction du SQL journalisé
     * @param traceCoordinator verrou exclusif partagé avec les autres captures de log
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse
     */
    public EndpointDiagnosisService(TargetHttpClient targetHttpClient, LogTailService logTailService,
            LogLineParser logLineParser, SqlLogParser sqlLogParser, TraceCoordinator traceCoordinator,
            JsonMapper jsonMapper) {
        this.targetHttpClient = targetHttpClient;
        this.logTailService = logTailService;
        this.logLineParser = logLineParser;
        this.sqlLogParser = sqlLogParser;
        this.traceCoordinator = traceCoordinator;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Appelle un endpoint et produit une synthèse combinée HTTP, SQL et logs.
     *
     * @param method méthode HTTP autorisée ({@code GET}, {@code HEAD}, {@code OPTIONS}, {@code POST})
     * @param path chemin relatif commençant par {@code /}
     * @param headersJson objet JSON optionnel de headers
     * @param body corps optionnel (autorisé uniquement avec {@code POST})
     * @param includeSql {@code true} (ou {@code null}) pour inclure le SQL normalisé et les alertes N+1
     * @param includeLogs {@code true} (ou {@code null}) pour inclure les événements WARN/ERROR et causes racines
     * @return la réponse JSON compacte du diagnostic
     * @throws SpringLensException si la requête est invalide ou si le snapshot du fichier de log
     *         échoue avant l'appel (lorsqu'une lecture de log est demandée)
     */
    public ObjectNode diagnose(String method, String path, String headersJson, String body, Boolean includeSql,
            Boolean includeLogs) {
        TargetHttpClient.PreparedRequest request = targetHttpClient.prepare(method, path, headersJson, body);
        boolean withSql = ToolArguments.defaultBoolean(includeSql, true);
        boolean withLogs = ToolArguments.defaultBoolean(includeLogs, true);
        // Complete any OAuth2 browser login before taking the lock or snapshotting the log.
        targetHttpClient.prepareAuthorization(request);
        return traceCoordinator.runExclusive(
                () -> doDiagnose(request, path, withSql, withLogs));
    }

    private ObjectNode doDiagnose(TargetHttpClient.PreparedRequest request, String originalPath, boolean includeSql,
            boolean includeLogs) {
        boolean needsLog = includeSql || includeLogs;
        HttpCallResult call;
        LogTailService.ReadResult read = null;
        SpringLensException logError = null;
        if (needsLog) {
            LogWindowCapture.Result capture = LogWindowCapture.capture(targetHttpClient, logTailService, request,
                    LogTailService.DIAGNOSE_MAX_LINES, LogTailService.DIAGNOSE_MAX_BYTES);
            call = capture.call();
            read = capture.read();
            logError = capture.logError();
        }
        else {
            call = targetHttpClient.execute(request);
        }

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("method", request.method());
        out.put("path", SecretMasker.maskText(originalPath));
        call.writeStatusTo(out);
        if (needsLog) {
            ObjectNode logNode = out.putObject("log");
            logNode.put("linesRead", read == null ? 0 : read.lines().size());
            logNode.put("truncated", read != null && read.truncated());
            putLogError(logNode, logError);
        }
        if (includeSql) {
            out.set("sql", buildSqlNode(read));
        }
        if (includeLogs) {
            out.set("logs", buildLogsNode(read));
        }
        call.writePreviewTo(out);
        return out;
    }

    private ObjectNode buildSqlNode(LogTailService.ReadResult read) {
        List<String> normalized = read == null ? List.of() : sqlLogParser.parse(read.lines());
        List<QueryCount> queries = NPlusOneDetector.aggregate(normalized);
        List<Alert> alerts = NPlusOneDetector.alerts(queries);
        ObjectNode sql = jsonMapper.createObjectNode();
        sql.put("sqlCount", normalized.size());
        sql.put("distinctQueryCount", queries.size());
        sql.put("nPlusOneThreshold", NPlusOneDetector.DEFAULT_THRESHOLD);
        ArrayNode alertsNode = sql.putArray("nPlusOneAlerts");
        for (Alert alert : alerts) {
            ObjectNode node = alertsNode.addObject();
            node.put("sql", alert.sql());
            node.put("count", alert.count());
        }
        ArrayNode queriesNode = sql.putArray("queries");
        for (QueryCount query : queries) {
            ObjectNode node = queriesNode.addObject();
            node.put("sql", query.sql());
            node.put("count", query.count());
        }
        return sql;
    }

    private ObjectNode buildLogsNode(LogTailService.ReadResult read) {
        List<LogEntry> entries = read == null ? List.of() : logLineParser.parse(read.lines(), true);
        int[] counts = new int[6];
        List<LogEntry> events = new ArrayList<>();
        Set<String> rootCauses = new LinkedHashSet<>();
        boolean rootCausesTruncated = false;
        for (LogEntry entry : entries) {
            countLevel(entry.level(), counts);
            int rank = LogLineParser.severityRank(entry.level());
            if (rank >= 3) {
                events.add(entry);
            }
            if (entry.rootCause() != null) {
                if (exceeds(entry.rootCause(), MAX_ROOT_CAUSE_SUMMARY_CHARS)) {
                    rootCausesTruncated = true;
                }
                String summary = ToolArguments.maskAndTruncate(entry.rootCause(), MAX_ROOT_CAUSE_SUMMARY_CHARS);
                if (!rootCauses.contains(summary)) {
                    if (rootCauses.size() < MAX_ROOT_CAUSES) {
                        rootCauses.add(summary);
                    }
                    else {
                        rootCausesTruncated = true;
                    }
                }
            }
        }

        boolean lineTruncated = false;
        ArrayNode eventsNode = jsonMapper.createArrayNode();
        int returned = Math.min(events.size(), MAX_EVENTS);
        for (int i = 0; i < returned; i++) {
            LogEntry entry = events.get(i);
            ObjectNode event = eventsNode.addObject();
            event.put("level", LogLineParser.normalizeLevel(entry.level()));
            if (entry.timestamp() != null) {
                event.put("timestamp", SecretMasker.maskText(entry.timestamp()));
            }
            if (entry.logger() != null) {
                event.put("logger", ToolArguments.maskAndTruncate(entry.logger(), MAX_TEXT_CHARS));
                lineTruncated |= exceeds(entry.logger(), MAX_TEXT_CHARS);
            }
            event.put("message", ToolArguments.maskAndTruncate(entry.message(), MAX_TEXT_CHARS));
            lineTruncated |= exceeds(entry.message(), MAX_TEXT_CHARS);
            if (entry.rootCause() != null) {
                event.put("rootCause", ToolArguments.maskAndTruncate(entry.rootCause(), MAX_ROOT_CAUSE_CHARS));
                lineTruncated |= exceeds(entry.rootCause(), MAX_ROOT_CAUSE_CHARS);
            }
        }

        ObjectNode logs = jsonMapper.createObjectNode();
        ObjectNode countsNode = logs.putObject("counts");
        countsNode.put("trace", counts[0]);
        countsNode.put("debug", counts[1]);
        countsNode.put("info", counts[2]);
        countsNode.put("warn", counts[3]);
        countsNode.put("error", counts[4]);
        countsNode.put("other", counts[5]);
        logs.put("count", returned);
        logs.put("truncated", events.size() > MAX_EVENTS);
        logs.put("lineTruncated", lineTruncated);
        logs.put("rootCausesTruncated", rootCausesTruncated);
        logs.set("events", eventsNode);
        ArrayNode rootCausesNode = logs.putArray("rootCauses");
        rootCauses.forEach(rootCausesNode::add);
        return logs;
    }

    private static boolean exceeds(String raw, int maxLength) {
        return SecretMasker.maskText(raw).length() > maxLength;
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
}
