package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.EndpointLogTraceService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code trace_endpoint_logs}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link EndpointLogTraceService}.</p>
 */
@Component
public class EndpointLogTools {

    private final EndpointLogTraceService endpointLogTraceService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code trace_endpoint_logs}.
     *
     * @param endpointLogTraceService service de capture des logs d'un appel d'endpoint
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public EndpointLogTools(EndpointLogTraceService endpointLogTraceService, JsonMapper jsonMapper) {
        this.endpointLogTraceService = endpointLogTraceService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code trace_endpoint_logs}.
     *
     * @param method méthode HTTP autorisée
     * @param path chemin relatif de l'endpoint cible
     * @param headersJson objet JSON optionnel de headers
     * @param body corps optionnel (autorisé uniquement avec {@code POST})
     * @param levelFilter niveau minimal de log optionnel
     * @param loggerFilter filtre optionnel sur le nom du logger
     * @param includeStackTrace inclure ou non les lignes de pile
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "trace_endpoint_logs",
            description = "Call one endpoint on the target Spring Boot application and report the new log entries "
                    + "emitted during the call, WITHOUT changing any logger level. Captures a log position before the "
                    + "call, reads only lines appended during the call (up to 5000 lines / 4 MiB), parses level, "
                    + "logger and message, optionally groups exception stack traces with a root cause, masks secrets "
                    + "and returns at most 200 entries with level counters. Optional filters: minimum level "
                    + "(TRACE/DEBUG/INFO/WARN/ERROR/FATAL) and case-insensitive logger-name substring. Only GET, HEAD, "
                    + "OPTIONS and explicitly requested POST are allowed. Requires SPRINGLENS_LOG_FILE. Avoid parallel "
                    + "traffic on the target while tracing.")
    public String traceEndpointLogs(
            @ToolParam(required = true, description = "HTTP method: GET, HEAD, OPTIONS, or POST.") String method,
            @ToolParam(required = true, description = "Relative path starting with '/', including optional query string, e.g. /api/orders?page=0.") String path,
            @ToolParam(required = false, description = "Optional JSON object of request header names to scalar values, e.g. {\"Accept\":\"application/json\"}. Header values are never logged or returned.") String headersJson,
            @ToolParam(required = false, description = "Optional raw request body, allowed only with POST (max 64 KiB).") String body,
            @ToolParam(required = false, description = "Optional minimum log level: TRACE, DEBUG, INFO, WARN, ERROR or FATAL. Omit to include all levels.") String levelFilter,
            @ToolParam(required = false, description = "Optional case-insensitive substring filter on the logger name, e.g. OrderService or org.hibernate.SQL.") String loggerFilter,
            @ToolParam(required = false, description = "If true, include continuation lines of exception stack traces and a rootCause field; default false.") Boolean includeStackTrace) {
        return ToolResults.run(jsonMapper, "trace_endpoint_logs",
                () -> endpointLogTraceService.trace(method, path, headersJson, body, levelFilter, loggerFilter,
                        includeStackTrace));
    }
}
