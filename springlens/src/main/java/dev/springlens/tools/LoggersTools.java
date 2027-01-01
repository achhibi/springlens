package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.LoggersInspectionService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_loggers}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link LoggersInspectionService}.</p>
 */
@Component
public class LoggersTools {

    private final LoggersInspectionService loggersInspectionService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_loggers}.
     *
     * @param loggersInspectionService service d'inspection des loggers Actuator
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public LoggersTools(LoggersInspectionService loggersInspectionService, JsonMapper jsonMapper) {
        this.loggersInspectionService = loggersInspectionService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_loggers}.
     *
     * @param filter filtre optionnel sur le nom de logger
     * @param onlyConfigured ne conserver que les loggers avec un niveau configuré explicite
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_loggers",
            description = "Inspect logger levels exposed by the target's Actuator /actuator/loggers endpoint: lists "
                    + "logger names with configuredLevel (null when inherited) and effectiveLevel, sorted by name. "
                    + "Optional case-insensitive substring filter on logger name, and onlyConfigured=true to return "
                    + "only loggers with an explicit configured level. Read-only: never changes any logger level. "
                    + "Up to 300 loggers are returned. Requires the Actuator loggers endpoint.")
    public String inspectLoggers(
            @ToolParam(required = false, description = "Optional case-insensitive substring filter on logger name, e.g. com.example or hibernate.") String filter,
            @ToolParam(required = false, description = "If true, only return loggers with an explicit configuredLevel; default false.") Boolean onlyConfigured) {
        return ToolResults.run(jsonMapper, "inspect_loggers",
                () -> loggersInspectionService.inspect(filter, onlyConfigured));
    }
}
