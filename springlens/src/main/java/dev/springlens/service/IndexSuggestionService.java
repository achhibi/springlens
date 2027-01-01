package dev.springlens.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import dev.springlens.security.SecretMasker;
import dev.springlens.service.schema.SchemaSnapshot;
import dev.springlens.service.schema.SchemaSnapshot.Column;
import dev.springlens.service.schema.SchemaSnapshot.Table;
import dev.springlens.service.schema.SchemaSnapshotLoader;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code suggest_indexes} tool: combines a {@code SELECT} EXPLAIN plan with the
 * actual database schema to propose indicative candidate indexes on the filter columns of Seq Scan nodes.
 *
 * <p>No DDL is generated or executed. Suggestions are derived from the filter columns of Seq Scan
 * nodes in the plan (recognized columns are looked up in the read-only schema via
 * {@link SchemaSnapshotLoader}), deduplicated, limited to
 * {@value #MAX_SUGGESTIONS} entries and accompanied by explicit hypotheses. A suggestion whose
 * leading columns are already covered by a valid and non-partial index on the table is
 * omitted.</p>
 */
@Service
public class IndexSuggestionService {

    /** Nombre maximal de suggestions renvoyées. */
    public static final int MAX_SUGGESTIONS = 20;

    /** Nombre maximal de colonnes proposées dans un index candidat. */
    public static final int MAX_COLUMNS = 4;

    private static final int MAX_FILTER_CHARS = 500;
    private static final int MAX_REASON_CHARS = 400;

    private final SqlExplainService sqlExplainService;
    private final ReadOnlyJdbcExecutor jdbcExecutor;
    private final SchemaSnapshotLoader schemaSnapshotLoader;
    private final JsonMapper jsonMapper;

/**
 * Creates the index suggestion service.
 *
 * @param sqlExplainService EXPLAIN execution and synthesis service
 * @param jdbcExecutor strictly read-only JDBC executor for loading the schema
 * @param schemaSnapshotLoader PostgreSQL schema loader
 * @param jsonMapper mapper Jackson used to construct the response
 */
    public IndexSuggestionService(SqlExplainService sqlExplainService, ReadOnlyJdbcExecutor jdbcExecutor,
            SchemaSnapshotLoader schemaSnapshotLoader, JsonMapper jsonMapper) {
        this.sqlExplainService = sqlExplainService;
        this.jdbcExecutor = jdbcExecutor;
        this.schemaSnapshotLoader = schemaSnapshotLoader;
        this.jsonMapper = jsonMapper;
    }

    private record FoundTable(Table table, boolean ambiguous) {
    }

    private record Suggestion(Table table, List<String> columns, String reason, Double planRows,
            String confidence) {
    }

    /**
     * Resultat du traitement des scans séquentiels : suggestions, compteur et tables ambiguës.
     */
    private record SuggestionResult(
            List<Suggestion> suggestions,
            int seqScansAnalyzed,
            Set<String> ambiguousTables
    ) {}

    /**
     * Analyse une requête et propose des suggestions d'index indicatives.
     *
     * @param sql {@code SELECT} ou {@code WITH ... SELECT} requête (validée comme lecture seule)
     * @param analyze {@code true} pour exécuter réellement la requête via {@code EXPLAIN ANALYZE} dans
     *        la transaction lecture seule ; {@code false} ou {@code null} pour une estimation uniquement
     * @return la réponse JSON compacte (résumé du plan, suggestions, hypothèses)
     * @throws dev.springlens.SpringLensException si le SQL est rejeté, la base n'est pas configurée/joignable
     *         ou si {@code EXPLAIN} échoue
     */
    public ObjectNode suggest(String sql, Boolean analyze) {
        boolean useAnalyze = Boolean.TRUE.equals(analyze);
        ObjectNode explain = sqlExplainService.explain(sql, useAnalyze);
        SchemaSnapshot snapshot = jdbcExecutor.execute(schemaSnapshotLoader::load);

        Map<String, List<Table>> tablesByName = indexTables(snapshot);
        SuggestionResult result = generateSuggestions(explain, tablesByName);
        List<Suggestion> suggestions = result.suggestions();
        int seqScansAnalyzed = result.seqScansAnalyzed();
        Set<String> ambiguousTables = result.ambiguousTables();

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("analyze", useAnalyze);
        out.put("sql", SecretMasker.maskText(text(explain.get("sql")) == null ? "" : text(explain.get("sql"))));
        out.set("plan", summarizePlan(explain));
        out.put("seqScansAnalyzed", seqScansAnalyzed);
        out.put("suggestionsCount", suggestions.size());
        ArrayNode suggestionsNode = out.putArray("suggestions");
        for (Suggestion suggestion : suggestions) {
            ObjectNode node = suggestionsNode.addObject();
            node.put("schema", suggestion.table().schema());
            node.put("table", suggestion.table().name());
            ArrayNode columnsNode = node.putArray("columns");
            suggestion.columns().forEach(columnsNode::add);
            node.put("reason", suggestion.reason());
            if (suggestion.planRows() != null) {
                node.put("planRows", suggestion.planRows());
            }
            node.put("confidence", suggestion.confidence());
        }

        ArrayNode hypotheses = out.putArray("hypotheses");
        hypotheses.add("Index suggestions are derived only from Seq Scan filters in the EXPLAIN plan and the "
                + "current PostgreSQL schema snapshot; they are indicative and must be validated.");
        hypotheses.add("No DDL is generated or executed by SpringLens; create indexes manually after reviewing "
                + "selectivity, write overhead and existing indexes.");
        hypotheses.add("Column order follows first appearance in the filter predicate, which may not match the "
                + "best selectivity or sort order.");
        if (!ambiguousTables.isEmpty()) {
            hypotheses.add("Ambiguous relation name(s) resolved heuristically: "
                    + String.join(", ", ambiguousTables) + ".");
        }
        if (suggestions.isEmpty()) {
            out.put("message", "No index suggestion could be derived from this plan (no filtered Seq Scan on a "
                    + "known table, or the leading columns are already covered by an existing index).");
        }
        out.put("ddlExecuted", false);
        return out;
    }

    /**
     * Traite les scans séquentiels du plan EXPLAIN et génère les suggestions d'index.
     *
     * @param explain plan EXPLAIN analysé
     * @param tablesByName tables connues par nom (minuscule)
     * @return le résultat contenant les suggestions, le compteur de scans et les tables ambiguës
     */
    private SuggestionResult generateSuggestions(ObjectNode explain, Map<String, List<Table>> tablesByName) {
        Set<String> ambiguousTables = new LinkedHashSet<>();
        List<Suggestion> suggestions = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int seqScansAnalyzed = 0;

        JsonNode seqScans = explain.get("seqScans");
        if (seqScans != null && seqScans.isArray()) {
            for (JsonNode scan : seqScans) {
                if (scan == null || !scan.isObject()) {
                    continue;
                }
                String relation = text(scan.get("relation"));
                String filter = text(scan.get("filter"));
                if (relation == null || filter == null || filter.isBlank()) {
                    continue;
                }
                FoundTable found = resolveTable(relation, tablesByName);
                if (found == null) {
                    continue;
                }
                if (found.ambiguous()) {
                    ambiguousTables.add(relation);
                }
                List<String> columns = extractColumns(found.table(), filter);
                if (columns.isEmpty() || coveredByExistingIndex(found.table(), columns)) {
                    continue;
                }
                seqScansAnalyzed++;
                String key = found.table().schema() + "\u0000" + found.table().name() + "\u0000"
                        + String.join("\u0000", columns);
                if (!seen.add(key)) {
                    continue;
                }
                if (suggestions.size() >= MAX_SUGGESTIONS) {
                    break;
                }
                String reason = "Sequential scan on '" + found.table().schema() + "." + found.table().name()
                        + "' filters on " + String.join(", ", columns) + ".";
                Double planRows = number(scan.get("actualRows"));
                if (planRows == null) {
                    planRows = number(scan.get("planRows"));
                }
                double effectiveRows = planRows == null ? 0.0 : planRows;
                String confidence = effectiveRows >= 100.0 ? "medium" : "low";
                suggestions.add(new Suggestion(found.table(), columns,
                        ToolArguments.maskAndTruncate(reason, MAX_REASON_CHARS), planRows, confidence));
            }
        }

        return new SuggestionResult(suggestions, seqScansAnalyzed, ambiguousTables);
    }

    private ObjectNode summarizePlan(ObjectNode explain) {
        ObjectNode plan = jsonMapper.createObjectNode();
        copyIfPresent(explain, plan, "analyze");
        copyIfPresent(explain, plan, "planningTimeMs");
        copyIfPresent(explain, plan, "executionTimeMs");
        copyIfPresent(explain, plan, "estimatedCost");
        copyIfPresent(explain, plan, "estimatedRows");
        copyIfPresent(explain, plan, "rowsScanned");
        JsonNode seqScans = explain.get("seqScans");
        JsonNode exactSeqScanCount = explain.get("seqScanCount");
        plan.put("seqScanCount", exactSeqScanCount != null && exactSeqScanCount.isNumber()
                ? exactSeqScanCount.longValue()
                : (seqScans != null && seqScans.isArray() ? seqScans.size() : 0));
        copyIfPresent(explain, plan, "seqScansTruncated");
        copyIfPresent(explain, plan, "warningsTruncated");
        JsonNode warnings = explain.get("warnings");
        if (warnings != null && warnings.isArray()) {
            plan.set("warnings", warnings.deepCopy());
        }
        return plan;
    }

    private static void copyIfPresent(ObjectNode source, ObjectNode target, String field) {
        JsonNode value = source.get(field);
        if (value != null && !value.isNull() && !value.isMissingNode()) {
            target.set(field, value);
        }
    }

    private static Map<String, List<Table>> indexTables(SchemaSnapshot snapshot) {
        Map<String, List<Table>> byName = new LinkedHashMap<>();
        if (snapshot == null || snapshot.tables() == null) {
            return byName;
        }
        for (Table table : snapshot.tables()) {
            if (table == null || table.name() == null) {
                continue;
            }
            byName.computeIfAbsent(table.name().toLowerCase(Locale.ROOT), key -> new ArrayList<>()).add(table);
        }
        return byName;
    }

    private static FoundTable resolveTable(String relation, Map<String, List<Table>> tablesByName) {
        String key = relation.toLowerCase(Locale.ROOT);
        List<Table> candidates = tablesByName.get(key);
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        if (candidates.size() == 1) {
            return new FoundTable(candidates.get(0), false);
        }
        for (Table candidate : candidates) {
            if ("public".equalsIgnoreCase(candidate.schema())) {
                return new FoundTable(candidate, true);
            }
        }
        return new FoundTable(candidates.get(0), true);
    }

    private static List<String> extractColumns(Table table, String filter) {
        record Hit(String name, int position) {
        }
        List<Hit> hits = new ArrayList<>();
        for (Column column : table.columns()) {
            if (column == null || column.name() == null || column.name().isBlank()) {
                continue;
            }
            Pattern pattern = Pattern.compile(
                    "(?i)(?<![A-Za-z0-9_$])" + Pattern.quote(column.name()) + "(?![A-Za-z0-9_$])");
            Matcher matcher = pattern.matcher(filter);
            if (matcher.find()) {
                hits.add(new Hit(column.name(), matcher.start()));
            }
        }
        hits.sort(Comparator.comparingInt(Hit::position));
        List<String> columns = new ArrayList<>();
        for (Hit hit : hits) {
            if (columns.size() >= MAX_COLUMNS) {
                break;
            }
            columns.add(hit.name());
        }
        return List.copyOf(columns);
    }

    private static boolean coveredByExistingIndex(Table table, List<String> candidateColumns) {
        if (table.indexes() == null || table.indexes().isEmpty() || candidateColumns.isEmpty()) {
            return false;
        }
        for (SchemaSnapshot.Index index : table.indexes()) {
            if (index == null || !index.valid()) {
                continue;
            }
            DbSchemaAnalyzer.IndexParse parsed = DbSchemaAnalyzer.parseIndexDefinition(index.definition());
            if (parsed.partial() || parsed.keyColumns().isEmpty()) {
                continue;
            }
            if (parsed.keyColumns().size() >= candidateColumns.size()
                    && prefixMatchesIgnoreCase(parsed.keyColumns(), candidateColumns)) {
                return true;
            }
        }
        return false;
    }

    private static boolean prefixMatchesIgnoreCase(List<String> indexColumns, List<String> candidateColumns) {
        for (int i = 0; i < candidateColumns.size(); i++) {
            if (!indexColumns.get(i).equalsIgnoreCase(candidateColumns.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || node.isObject() || node.isArray()) {
            return null;
        }
        return node.asString();
    }

    private static Double number(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isNumber()) {
            return null;
        }
        return node.doubleValue();
    }
}