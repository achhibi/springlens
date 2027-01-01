package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.EndpointTraceService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code trace_endpoint_sql}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link EndpointTraceService}.</p>
 */
@Component
public class TraceTools {

    private final EndpointTraceService endpointTraceService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code trace_endpoint_sql}.
     *
     * @param endpointTraceService service de trace d'endpoint et d'extraction SQL
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public TraceTools(EndpointTraceService endpointTraceService, JsonMapper jsonMapper) {
        this.endpointTraceService = endpointTraceService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code trace_endpoint_sql}.
     *
     * @param method méthode HTTP autorisée
     * @param path chemin relatif de l'endpoint cible
     * @param headersJson objet JSON optionnel de headers
     * @param body corps optionnel (autorisé uniquement avec {@code POST})
     * @return la réponse JSON compacte de la trace, ou un objet d'erreur stable
     */
    @Tool(name = "trace_endpoint_sql",
            description = "Call one endpoint on the target Spring Boot application and report the new SQL logged "
                    + "between the log position taken just before the call and just after it. Returns HTTP status, "
                    + "duration, total SQL count, distinct normalized queries (string/number literals replaced by '?', "
                    + "no raw values) and N+1 alerts for every normalized query executed more than 3 times with the exact "
                    + "count. Only GET, HEAD, OPTIONS and explicitly requested POST are allowed. Requires "
                    + "SPRINGLENS_LOG_FILE. Avoid parallel traffic on the target while tracing.")
    public String traceEndpointSql(
            @ToolParam(required = true, description = "HTTP method: GET, HEAD, OPTIONS, or POST.") String method,
            @ToolParam(required = true, description = "Relative path starting with '/', including optional query string, e.g. /api/orders?page=0.") String path,
            @ToolParam(required = false, description = "Optional JSON object of request header names to scalar values, e.g. {\"Accept\":\"application/json\"}. Header values are never logged or returned.") String headersJson,
            @ToolParam(required = false, description = "Optional raw request body, allowed only with POST (max 64 KiB).") String body) {
        return ToolResults.run(jsonMapper, "trace_endpoint_sql",
                () -> endpointTraceService.trace(method, path, headersJson, body));
    }
}
