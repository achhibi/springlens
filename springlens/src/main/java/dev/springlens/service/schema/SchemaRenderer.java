package dev.springlens.service.schema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import dev.springlens.ErrorCodes;
import dev.springlens.service.DbSchemaAnalyzer;
import dev.springlens.service.DbSchemaAnalyzer.IndexParse;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Rend un {@link SchemaSnapshot} en réponse JSON compacte pour l'outil
 * {@code inspect_db_schema} : compteurs, tables filtrées et plafonnées, avertissements
 * {@code MISSING_FK_INDEX}.
 *
 * <p>Les avertissements d'index manquant sont calculés sur <em>toutes</em> les tables avant
 * filtrage et plafonnement, afin qu'un filtre sur une table ne masque jamais un problème
 * concernant une autre table. Le filtre (insensible à la casse) porte sur le nom de table ou
 * {@code schema.table} ; il n'est jamais envoyé à PostgreSQL. La liste
 * {@code foreignKeyWarnings} est plafonnée à {@value #MAX_FK_WARNINGS} entrées
 * ({@code foreignKeyWarningsTruncated}), tandis que {@code counts.foreignKeysWithoutIndex}
 * reste exact.</p>
 */
public final class SchemaRenderer {

    /** Nombre maximal de tables détaillées retournées. */
    public static final int MAX_TABLES = 100;

    /** Nombre maximal d'avertissements {@code MISSING_FK_INDEX} détaillés retournés. */
    public static final int MAX_FK_WARNINGS = 200;

    private static final int MAX_DEFAULT_CHARS = 300;
    private static final int MAX_DEFINITION_CHARS = 1000;

    private final JsonMapper jsonMapper;

    /**
     * Crée un moteur de rendu de schéma.
     *
     * @param jsonMapper mapper Jackson utilisé pour construire les nœuds de sortie
     */
    public SchemaRenderer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Produit la réponse JSON de {@code inspect_db_schema}.
     *
     * @param snapshot instantané du schéma chargé depuis PostgreSQL
     * @param filter filtre de table déjà nettoyé, ou {@code null}
     * @return le nœud résultat (compteurs, {@code tables}, {@code foreignKeyWarnings})
     */
    public ObjectNode render(SchemaSnapshot snapshot, String filter) {
        List<SchemaSnapshot.Table> allTables = new ArrayList<>(snapshot.tables());
        allTables.sort(Comparator.comparing(SchemaSnapshot.Table::schema).thenComparing(SchemaSnapshot.Table::name));

        List<ObjectNode> warnings = new ArrayList<>();
        int foreignKeyCount = 0;
        int missingIndexCount = 0;
        for (SchemaSnapshot.Table table : allTables) {
            for (SchemaSnapshot.ForeignKey fk : table.foreignKeys()) {
                foreignKeyCount++;
                if (!fk.hasSupportingIndex()) {
                    missingIndexCount++;
                    if (warnings.size() < MAX_FK_WARNINGS) {
                        ObjectNode warning = jsonMapper.createObjectNode();
                        warning.put("code", ErrorCodes.MISSING_FK_INDEX);
                        warning.put("schema", table.schema());
                        warning.put("table", table.name());
                        warning.put("constraint", fk.name());
                        ArrayNode columns = warning.putArray("columns");
                        fk.columns().forEach(columns::add);
                        warning.put("message", "Foreign key '" + fk.name() + "' on '" + table.schema() + "."
                                + table.name()
                                + "' has no valid, non-partial index whose leading columns cover ("
                                + String.join(", ", fk.columns())
                                + "); add one to keep joins and parent deletes/updates fast.");
                        warnings.add(warning);
                    }
                }
            }
        }

        List<SchemaSnapshot.Table> matched = new ArrayList<>();
        String needle = filter == null ? null : filter.toLowerCase(Locale.ROOT);
        for (SchemaSnapshot.Table table : allTables) {
            if (needle == null
                    || table.name().toLowerCase(Locale.ROOT).contains(needle)
                    || (table.schema() + "." + table.name()).toLowerCase(Locale.ROOT).contains(needle)) {
                matched.add(table);
            }
        }

        ObjectNode result = jsonMapper.createObjectNode();
        if (filter != null) {
            result.put("tableFilter", filter);
        }
        ObjectNode counts = result.putObject("counts");
        counts.put("tablesTotal", allTables.size());
        counts.put("tablesMatched", matched.size());
        counts.put("tablesReturned", Math.min(matched.size(), MAX_TABLES));
        counts.put("foreignKeys", foreignKeyCount);
        counts.put("foreignKeysWithoutIndex", missingIndexCount);
        result.put("truncated", matched.size() > MAX_TABLES);
        result.put("foreignKeyWarningsTruncated", missingIndexCount > MAX_FK_WARNINGS);

        ArrayNode tablesNode = result.putArray("tables");
        matched.stream().limit(MAX_TABLES).forEach(table -> tablesNode.add(renderTable(table)));

        ArrayNode warningsNode = result.putArray("foreignKeyWarnings");
        warnings.forEach(warningsNode::add);
        return result;
    }

    private ObjectNode renderTable(SchemaSnapshot.Table table) {
        ObjectNode out = jsonMapper.createObjectNode();
        out.put("schema", table.schema());
        out.put("table", table.name());
        ArrayNode columnsNode = out.putArray("columns");
        for (SchemaSnapshot.Column column : table.columns()) {
            ObjectNode col = columnsNode.addObject();
            col.put("name", column.name());
            col.put("type", column.type());
            col.put("nullable", column.nullable());
            if (column.defaultValue() != null) {
                col.put("default", truncate(column.defaultValue(), MAX_DEFAULT_CHARS));
            }
            col.put("primaryKey", column.primaryKey());
        }
        ArrayNode fkNode = out.putArray("foreignKeys");
        for (SchemaSnapshot.ForeignKey fk : table.foreignKeys()) {
            ObjectNode fkOut = fkNode.addObject();
            fkOut.put("name", fk.name());
            ArrayNode cols = fkOut.putArray("columns");
            fk.columns().forEach(cols::add);
            ObjectNode references = fkOut.putObject("references");
            references.put("schema", fk.targetSchema());
            references.put("table", fk.targetTable());
            ArrayNode targetCols = references.putArray("columns");
            fk.targetColumns().forEach(targetCols::add);
            fkOut.put("hasSupportingIndex", fk.hasSupportingIndex());
        }
        ArrayNode indexesNode = out.putArray("indexes");
        for (SchemaSnapshot.Index index : table.indexes()) {
            IndexParse parse = DbSchemaAnalyzer.parseIndexDefinition(index.definition());
            ObjectNode idxOut = indexesNode.addObject();
            idxOut.put("name", index.name());
            ArrayNode cols = idxOut.putArray("columns");
            parse.keyColumns().forEach(cols::add);
            idxOut.put("unique", index.unique());
            idxOut.put("valid", index.valid());
            idxOut.put("partial", parse.partial());
            idxOut.put("expression", parse.hasExpression());
            if (parse.hasInclude()) {
                idxOut.put("include", true);
            }
            if (index.definition() != null) {
                idxOut.put("definition", truncate(index.definition(), MAX_DEFINITION_CHARS));
            }
        }
        return out;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }
}
