package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.TopQueriesService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_top_queries}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link TopQueriesService}.</p>
 */
@Component
public class TopQueriesTools {

    private final TopQueriesService topQueriesService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_top_queries}.
     *
     * @param topQueriesService service d'inspection de {@code pg_stat_statements}
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public TopQueriesTools(TopQueriesService topQueriesService, JsonMapper jsonMapper) {
        this.topQueriesService = topQueriesService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_top_queries}.
     *
     * @param orderBy critère de tri ({@code totalTime} ou {@code meanTime})
     * @param minCalls nombre minimal d'appels
     * @param limit nombre maximal de requêtes renvoyées
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_top_queries",
            description = "Inspect the most expensive SQL statements recorded by PostgreSQL pg_stat_statements in "
                    + "read-only mode. Returns normalized and masked queries (literals replaced by '?') aggregated with "
                    + "calls, totalTimeMs, meanTimeMs and rows. Order by totalTime (default) or meanTime, filter with "
                    + "minCalls (>= 1, default 1) and cap with limit (1-100, default 20). Returns "
                    + "PG_STAT_STATEMENTS_UNAVAILABLE with a setup hint when the extension view is missing or not "
                    + "preloaded. Requires SPRINGLENS_DB_URL.")
    public String inspectTopQueries(
            @ToolParam(required = false, description = "Sort order: totalTime (default) or meanTime.") String orderBy,
            @ToolParam(required = false, description = "Minimum number of calls to include a query (>= 1); default 1.") Integer minCalls,
            @ToolParam(required = false, description = "Maximum number of queries returned (1-100); default 20.") Integer limit) {
        return ToolResults.run(jsonMapper, "inspect_top_queries",
                () -> topQueriesService.inspect(orderBy, minCalls, limit));
    }
}
