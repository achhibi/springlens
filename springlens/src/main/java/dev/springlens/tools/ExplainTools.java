package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.SqlExplainService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code explain_sql_query}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link SqlExplainService}.</p>
 */
@Component
public class ExplainTools {

    private final SqlExplainService sqlExplainService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code explain_sql_query}.
     *
     * @param sqlExplainService service d'explication de requêtes SQL
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public ExplainTools(SqlExplainService sqlExplainService, JsonMapper jsonMapper) {
        this.sqlExplainService = sqlExplainService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code explain_sql_query}.
     *
     * @param sql requête {@code SELECT} ou {@code WITH ... SELECT} en lecture seule
     * @param analyze {@code true} pour exécuter réellement la requête avec {@code ANALYZE}
     * @return la synthèse JSON du plan, ou un objet d'erreur stable
     */
    @Tool(name = "explain_sql_query",
            description = "Run EXPLAIN on a single read-only PostgreSQL query on the configured local database and "
                    + "return a compact plan summary: estimated cost, planning time, Seq Scans, warnings, and flattened "
                    + "plan nodes. With analyze=true the query is executed inside a read-only transaction that is always "
                    + "rolled back, adding real execution time, rows scanned and buffer usage. Only one SELECT or "
                    + "WITH ... SELECT statement is accepted; INSERT/UPDATE/DELETE/DDL, SELECT INTO, row locking and "
                    + "multiple statements are rejected.")
    public String explainSqlQuery(
            @ToolParam(required = true, description = "Single read-only SELECT or WITH ... SELECT statement (optional trailing semicolon).") String sql,
            @ToolParam(required = false, description = "If true, run EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON); default false (estimate only, nothing is executed).") Boolean analyze) {
        return ToolResults.run(jsonMapper, "explain_sql_query",
                () -> sqlExplainService.explain(sql, analyze));
    }
}
