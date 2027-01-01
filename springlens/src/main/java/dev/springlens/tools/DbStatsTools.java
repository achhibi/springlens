package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.DbStatsService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_db_stats}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link DbStatsService}.</p>
 */
@Component
public class DbStatsTools {

    private final DbStatsService dbStatsService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_db_stats}.
     *
     * @param dbStatsService service d'inspection des statistiques PostgreSQL
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public DbStatsTools(DbStatsService dbStatsService, JsonMapper jsonMapper) {
        this.dbStatsService = dbStatsService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_db_stats}.
     *
     * @param tableFilter filtre optionnel sur le nom de table ou {@code schema.table}
     * @param includeUnusedIndexes inclure ou non la liste des index inutilisés
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_db_stats",
            description = "Inspect PostgreSQL table and index statistics in read-only mode from pg_stat_user_tables "
                    + "and pg_stat_user_indexes: sequential and index scan counts, live and dead tuple counts, dead "
                    + "tuple ratio, modifications since analyze, last vacuum/analyze timestamps and relation/index "
                    + "sizes. Also lists unused indexes (idx_scan = 0), flagging constraint-backed indexes "
                    + "(primary/unique) as not droppable. Optional case-insensitive tableFilter on table name or "
                    + "schema.table and includeUnusedIndexes (default true). Up to 200 tables are returned. Requires "
                    + "SPRINGLENS_DB_URL.")
    public String inspectDbStats(
            @ToolParam(required = false, description = "Optional case-insensitive substring filter on table name or schema.table, e.g. order.") String tableFilter,
            @ToolParam(required = false, description = "If true (default), include indexes that have never been scanned.") Boolean includeUnusedIndexes) {
        return ToolResults.run(jsonMapper, "inspect_db_stats",
                () -> dbStatsService.inspect(tableFilter, includeUnusedIndexes));
    }
}
