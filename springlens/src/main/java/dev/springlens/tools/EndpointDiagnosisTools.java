package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.EndpointDiagnosisService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code diagnose_endpoint}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link EndpointDiagnosisService}.</p>
 */
@Component
public class EndpointDiagnosisTools {

    private final EndpointDiagnosisService endpointDiagnosisService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code diagnose_endpoint}.
     *
     * @param endpointDiagnosisService service de diagnostic combiné d'un endpoint
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public EndpointDiagnosisTools(EndpointDiagnosisService endpointDiagnosisService, JsonMapper jsonMapper) {
        this.endpointDiagnosisService = endpointDiagnosisService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code diagnose_endpoint}.
     *
     * @param method méthode HTTP autorisée
     * @param path chemin relatif de l'endpoint cible
     * @param headersJson objet JSON optionnel de headers
     * @param body corps optionnel (autorisé uniquement avec {@code POST})
     * @param includeSql inclure ou non la section SQL
     * @param includeLogs inclure ou non la section logs WARN/ERROR
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "diagnose_endpoint",
            description = "Diagnose one call to the target Spring Boot application in a single HTTP call and log "
                    + "window: returns HTTP status and duration, normalized SQL queries with N+1 alerts (includeSql), "
                    + "WARN/ERROR log events with root causes of exceptions (includeLogs), and a masked response preview. "
                    + "Does not change any logger level. Both includeSql and includeLogs default to true; when both are "
                    + "false no log file is read. Requires SPRINGLENS_LOG_FILE unless both are false. Only GET, HEAD, "
                    + "OPTIONS and explicitly requested POST are allowed. Avoid parallel traffic on the target while "
                    + "diagnosing.")
    public String diagnoseEndpoint(
            @ToolParam(required = true, description = "HTTP method: GET, HEAD, OPTIONS, or POST.") String method,
            @ToolParam(required = true, description = "Relative path starting with '/', including optional query string, e.g. /api/orders/42.") String path,
            @ToolParam(required = false, description = "Optional JSON object of request header names to scalar values. Header values are never logged or returned.") String headersJson,
            @ToolParam(required = false, description = "Optional raw request body, allowed only with POST (max 64 KiB).") String body,
            @ToolParam(required = false, description = "If true (default), include normalized SQL, query counts and N+1 alerts.") Boolean includeSql,
            @ToolParam(required = false, description = "If true (default), include WARN/ERROR log events and root causes.") Boolean includeLogs) {
        return ToolResults.run(jsonMapper, "diagnose_endpoint",
                () -> endpointDiagnosisService.diagnose(method, path, headersJson, body, includeSql, includeLogs));
    }
}
