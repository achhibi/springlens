package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.DbActivityService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_db_activity}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link DbActivityService}.</p>
 */
@Component
public class DbActivityTools {

    private final DbActivityService dbActivityService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_db_activity}.
     *
     * @param dbActivityService service d'inspection de l'activité PostgreSQL
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public DbActivityTools(DbActivityService dbActivityService, JsonMapper jsonMapper) {
        this.dbActivityService = dbActivityService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_db_activity}.
     *
     * @param minDurationMs durée minimale des sessions en millisecondes
     * @param includeIdleInTransaction inclure les sessions {@code idle in transaction}
     * @param maxRows nombre maximal de sessions renvoyées
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_db_activity",
            description = "Inspect current PostgreSQL activity in read-only mode using fixed queries on "
                    + "pg_stat_activity and pg_locks: active sessions and idle-in-transaction sessions, long-running "
                    + "queries, wait events and blocking chains (blocked_pid -> blocking_pid). SQL text is normalized "
                    + "(literals replaced by '?') and truncated; session metadata is masked and truncated. Optional "
                    + "minDurationMs (0-86400000, default 0), "
                    + "includeIdleInTransaction (default true) and maxRows (1-200, default 50); sessions are sorted by "
                    + "duration descending. Requires SPRINGLENS_DB_URL.")
    public String inspectDbActivity(
            @ToolParam(required = false, description = "Minimum session duration in milliseconds (0-86400000); default 0.") Integer minDurationMs,
            @ToolParam(required = false, description = "If true (default), include 'idle in transaction' sessions.") Boolean includeIdleInTransaction,
            @ToolParam(required = false, description = "Maximum number of sessions returned (1-200); default 50.") Integer maxRows) {
        return ToolResults.run(jsonMapper, "inspect_db_activity",
                () -> dbActivityService.inspect(minDurationMs, includeIdleInTransaction, maxRows));
    }
}
