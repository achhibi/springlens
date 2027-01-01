package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.IndexSuggestionService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code suggest_indexes}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link IndexSuggestionService}.</p>
 */
@Component
public class IndexSuggestionTools {

    private final IndexSuggestionService indexSuggestionService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code suggest_indexes}.
     *
     * @param indexSuggestionService service de suggestion d'index
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public IndexSuggestionTools(IndexSuggestionService indexSuggestionService, JsonMapper jsonMapper) {
        this.indexSuggestionService = indexSuggestionService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code suggest_indexes}.
     *
     * @param sql requête {@code SELECT} ou {@code WITH ... SELECT} en lecture seule
     * @param analyze exécuter ou non la requête avec {@code EXPLAIN ANALYZE} en lecture seule
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "suggest_indexes",
            description = "Run EXPLAIN (estimate only, or EXPLAIN ANALYZE when analyze=true inside a read-only "
                    + "transaction) on one read-only PostgreSQL query, load the current schema snapshot, and propose "
                    + "INDICATIVE candidate indexes for columns used in Seq Scan filters. Returns the summarized plan, "
                    + "candidate columns per table, confidence, explicit hypotheses, and never generates or executes "
                    + "DDL (ddlExecuted=false). Suggestions whose leading columns are already covered by a valid "
                    + "non-partial index are omitted. Only SELECT or WITH ... SELECT statements are accepted. Requires "
                    + "SPRINGLENS_DB_URL.")
    public String suggestIndexes(
            @ToolParam(required = true, description = "Single read-only SELECT or WITH ... SELECT statement (optional trailing semicolon).") String sql,
            @ToolParam(required = false, description = "If true, run EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON); default false (estimate only, nothing is executed).") Boolean analyze) {
        return ToolResults.run(jsonMapper, "suggest_indexes",
                () -> indexSuggestionService.suggest(sql, analyze));
    }
}
