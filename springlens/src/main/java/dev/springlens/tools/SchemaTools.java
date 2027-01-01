package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.DbSchemaService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_db_schema}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link DbSchemaService}.</p>
 */
@Component
public class SchemaTools {

    private final DbSchemaService dbSchemaService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_db_schema}.
     *
     * @param dbSchemaService service d'inspection du schéma PostgreSQL
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public SchemaTools(DbSchemaService dbSchemaService, JsonMapper jsonMapper) {
        this.dbSchemaService = dbSchemaService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_db_schema}.
     *
     * @param tableFilter filtre optionnel insensible à la casse sur le nom de table ou
     *        {@code schema.table}
     * @return la description JSON du schéma, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_db_schema",
            description = "Inspect the configured local PostgreSQL schema in read-only mode: tables, columns "
                    + "(type, nullability, default, primary key), foreign keys, indexes, and foreign keys that have no "
                    + "supporting index (MISSING_FK_INDEX warnings). Use tableFilter to restrict the detailed table list "
                    + "by table name or schema.table. Missing-index warnings are always computed across all tables.")
    public String inspectDbSchema(
            @ToolParam(required = false, description = "Optional case-insensitive substring filter on table name or schema.table, e.g. order.") String tableFilter) {
        return ToolResults.run(jsonMapper, "inspect_db_schema",
                () -> dbSchemaService.inspect(tableFilter));
    }
}
