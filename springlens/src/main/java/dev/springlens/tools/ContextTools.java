package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.ContextInspectionService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_spring_context}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link ContextInspectionService}.</p>
 */
@Component
public class ContextTools {

    private final ContextInspectionService contextInspectionService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_spring_context}.
     *
     * @param contextInspectionService service d'inspection des sections Actuator
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public ContextTools(ContextInspectionService contextInspectionService, JsonMapper jsonMapper) {
        this.contextInspectionService = contextInspectionService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_spring_context}.
     *
     * @param section section à inspecter ({@code beans}, {@code conditions}, {@code mappings},
     *        {@code env} ou {@code flyway})
     * @param filter filtre de sous-chaîne optionnel, insensible à la casse
     * @return la réponse JSON compacte de la section, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_spring_context",
            description = "Inspect one section of the target Spring Boot application's Actuator context. "
                    + "Sections: beans (bean names, types, scopes, dependencies), conditions (positive/negative "
                    + "auto-configuration conditions with the exact outcome message), mappings (HTTP patterns, methods, "
                    + "handlers), env (property sources and values with secrets masked as ***MASKED***), flyway "
                    + "(migrations, states and failed count). Returns compact JSON capped for readability.")
    public String inspectSpringContext(
            @ToolParam(required = true,
                    description = "Actuator section to inspect: beans, conditions, mappings, env or flyway.") String section,
            @ToolParam(required = false,
                    description = "Optional case-insensitive substring filter applied to the projected entries "
                            + "(for example a bean name, a condition source, a URL pattern, a property key or a migration script).") String filter) {
        return ToolResults.run(jsonMapper, "inspect_spring_context",
                () -> contextInspectionService.inspect(section, filter));
    }
}
