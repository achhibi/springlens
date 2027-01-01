package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.BurstDebugService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code debug_burst}.
 *
 * <p>La méthode annotée {@link Tool} est découverte par {@code MethodToolCallbackProvider} (voir
 * {@code McpToolsConfig}) : sa description et celles de ses paramètres sont rédigées en anglais
 * car elles sont lues par le modèle client. La logique métier et la traduction des erreurs en
 * JSON sont déléguées à {@link BurstDebugService} et {@link ToolResults}.</p>
 */
@Component
public class BurstDebugTools {

    private final BurstDebugService burstDebugService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code debug_burst}.
     *
     * @param burstDebugService service de capture de logs ciblée
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public BurstDebugTools(BurstDebugService burstDebugService, JsonMapper jsonMapper) {
        this.burstDebugService = burstDebugService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code debug_burst}.
     *
     * @param loggerName nom du logger à élever temporairement
     * @param level niveau temporaire ({@code DEBUG} ou {@code TRACE})
     * @param method méthode HTTP autorisée
     * @param path chemin relatif de l'endpoint cible
     * @param headersJson objet JSON optionnel de headers
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "debug_burst",
            description = "Temporarily raise one logger to DEBUG or TRACE through Actuator, call one endpoint on the "
                    + "target application, capture up to 200 new log lines (secrets masked, long lines shortened), then "
                    + "ALWAYS restore the original configured level (null means inherited) and verify it. Returns the "
                    + "original levels, HTTP status, duration, captured lines, levelRestored and any restoreError. Only "
                    + "GET, HEAD, OPTIONS and explicitly requested POST (empty body) are allowed. Requires the Actuator "
                    + "loggers endpoint and SPRINGLENS_LOG_FILE.")
    public String debugBurst(
            @ToolParam(required = true, description = "Logger name to raise temporarily, e.g. com.example.OrderService or org.hibernate.SQL.") String loggerName,
            @ToolParam(required = true, description = "Temporary level: DEBUG or TRACE only.") String level,
            @ToolParam(required = true, description = "HTTP method: GET, HEAD, OPTIONS, or POST.") String method,
            @ToolParam(required = true, description = "Relative path starting with '/', including optional query string, e.g. /api/orders/42.") String path,
            @ToolParam(required = false, description = "Optional JSON object of request header names to scalar values. Header values are never logged or returned.") String headersJson) {
        return ToolResults.run(jsonMapper, "debug_burst",
                () -> burstDebugService.debugBurst(loggerName, level, method, path, headersJson));
    }
}
