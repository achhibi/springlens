package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.ActuatorMetricsService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_actuator_metrics}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link ActuatorMetricsService}.</p>
 */
@Component
public class ActuatorMetricsTools {

    private final ActuatorMetricsService actuatorMetricsService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_actuator_metrics}.
     *
     * @param actuatorMetricsService service d'inspection des métriques Actuator
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public ActuatorMetricsTools(ActuatorMetricsService actuatorMetricsService, JsonMapper jsonMapper) {
        this.actuatorMetricsService = actuatorMetricsService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_actuator_metrics}.
     *
     * @param metric nom de métrique optionnel
     * @param tagsJson objet JSON optionnel de tags
     * @return la liste des métriques ou le détail de la métrique, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_actuator_metrics",
            description = "Inspect Micrometer metrics exposed by the target's Actuator endpoint. Without metric, "
                    + "lists available metric names (sorted, up to 300). With metric (for example "
                    + "http.server.requests), returns description, baseUnit, measurements and availableTags, optionally "
                    + "filtered by tagsJson (a JSON object of tag names to scalar values such as "
                    + "{\"uri\":\"/api/orders\",\"method\":\"GET\"}). Requires the Actuator metrics endpoint. Unknown "
                    + "metrics return METRIC_NOT_FOUND.")
    public String inspectActuatorMetrics(
            @ToolParam(required = false, description = "Optional exact metric name, e.g. http.server.requests. Omit to list metric names.") String metric,
            @ToolParam(required = false, description = "Optional JSON object of tag names to scalar values, e.g. {\"uri\":\"/api/orders\"}. Only valid together with metric.") String tagsJson) {
        return ToolResults.run(jsonMapper, "inspect_actuator_metrics",
                () -> actuatorMetricsService.inspect(metric, tagsJson));
    }
}
