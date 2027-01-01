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
 * Implémente l'outil {@code trace_endpoint_sql}.
 *
 * <p>Déroulé d'une trace :</p>
 * <ol>
 *   <li>validation complète de la requête HTTP ({@link TargetHttpClient#prepare}) avant tout effet
 *       de bord ;</li>
 *   <li>prise exclusive du verrou log/trace ({@link TraceCoordinator}) ;</li>
 *   <li>snapshot de la position courante du fichier de log <em>avant</em> l'appel ;</li>
 *   <li>appel HTTP vers la cible (les statuts 4xx/5xx sont des résultats normaux, une erreur de
 *       transport est exposée dans {@code httpError}) ;</li>
 *   <li>courte attente de vidage des appenders, lecture des seules lignes ajoutées depuis le
 *       snapshot (plafonnées par {@link LogTailService#TRACE_MAX_LINES} et
 *       {@link LogTailService#TRACE_MAX_BYTES}), extraction SQL, normalisation et détection
 *       N+1 ;</li>
 *   <li>assemblage de la réponse JSON compacte.</li>
 * </ol>
 *
 * <p>Une erreur de lecture du fichier de log après l'appel n'échoue pas l'outil : elle est
 * journalisée en {@code WARN} et exposée dans {@code log.error}. Une erreur de snapshot, en
 * revanche, est propagée avant l'appel cible.</p>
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
     * Crée le service de trace d'endpoint.
     *
     * @param targetHttpClient client HTTP vers l'application cible
     * @param logTailService lecture incrémentale du fichier de log
     * @param sqlLogParser extraction et normalisation du SQL depuis les lignes de log
     * @param traceCoordinator verrou exclusif partagé avec {@code debug_burst}
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse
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
     * Appelle un endpoint de la cible et retourne le SQL journalisé pendant l'appel, avec les
     * alertes N+1.
     *
     * @param method méthode HTTP autorisée ({@code GET}, {@code HEAD}, {@code OPTIONS}, {@code POST})
     * @param path chemin relatif commençant par {@code /}
     * @param headersJson objet JSON optionnel de headers
     * @param body corps optionnel (autorisé uniquement avec {@code POST})
     * @return la réponse JSON compacte de la trace
     * @throws SpringLensException si la requête est invalide ou si le snapshot du fichier de log
     *         échoue avant l'appel cible
     */
    public ObjectNode trace(String method, String path, String headersJson, String body) {
        // Valider la requête avant de prendre le verrou ou de toucher au log.
        TargetHttpClient.PreparedRequest request = targetHttpClient.prepare(method, path, headersJson, body);
        return traceCoordinator.runExclusive(() -> doTrace(request, path));
    }

    private ObjectNode doTrace(TargetHttpClient.PreparedRequest request, String originalPath) {
        // 1. Position de fin de fichier AVANT l'appel HTTP.
        LogTailService.LogSnapshot snapshot = logTailService.snapshot();

        // 2. Appel de la cible. Les 4xx/5xx sont des résultats normaux ; les échecs transport vont dans httpError.
        HttpCallResult call = targetHttpClient.execute(request);

        // 3. Laisser les appenders asynchrones vider, puis lire uniquement ce qui a été ajouté depuis le snapshot.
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
