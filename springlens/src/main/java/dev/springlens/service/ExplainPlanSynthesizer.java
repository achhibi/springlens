package dev.springlens.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;

import org.springframework.stereotype.Component;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static dev.springlens.json.JsonNodes.numberOrNull;
import static dev.springlens.json.JsonNodes.textOrNull;
import static dev.springlens.json.JsonNodes.putIfNotNull;
import static dev.springlens.json.JsonNodes.putNumberIfPresent;

/**
 * Transforme la sortie PostgreSQL {@code EXPLAIN (FORMAT JSON)} en synthèse compacte et
 * exploitable : coût estimé, temps d'exécution réel, lignes lues, scans séquentiels, buffers et
 * liste aplatie des nœuds du plan.
 *
 * <p>Règles de calcul :</p>
 * <ul>
 *   <li>{@code rowsScanned} (mode {@code analyze} uniquement) est la somme de
 *       {@code Actual Rows * Actual Loops} sur les nœuds de lecture ({@code Seq Scan},
 *       {@code Index Scan}, {@code Index Only Scan}, {@code Bitmap Heap Scan}, {@code Tid Scan},
 *       {@code Tid Range Scan}, {@code Sample Scan}, {@code Foreign Scan}) ;</li>
 *   <li>les buffers proviennent du nœud racine du plan ({@code Shared Hit Blocks}, etc.) ;</li>
 *   <li>{@code nodes} est aplati en pré-ordre (enfants dans l'ordre) et plafonné à
 *       {@value #MAX_NODES} entrées ({@code nodesTruncated}), tandis que {@code nodeCount} couvre
 *       tout l'arbre ;</li>
 *   <li>{@code seqScans} et {@code warnings} sont plafonnés respectivement à
 *       {@value #MAX_SEQ_SCANS} et {@value #MAX_WARNINGS} entrées
 *       ({@code seqScansTruncated}, {@code warningsTruncated}), tandis que {@code seqScanCount}
 *       compte tous les {@code Seq Scan} de l'arbre ;</li>
 *   <li>{@code analyze=true} sans {@code Execution Time} dans la sortie est traité comme une
 *       estimation seule ;</li>
 *   <li>chaque {@code Seq Scan} produit un avertissement et une entrée dans {@code seqScans} tant
 *       que les plafonds ne sont pas atteints.</li>
 * </ul>
 */
@Component
public class ExplainPlanSynthesizer {

    /** Nombre maximal de nœuds détaillés dans {@code nodes}. */
    public static final int MAX_NODES = 100;

    /** Nombre maximal de scans séquentiels détaillés dans {@code seqScans}. */
    public static final int MAX_SEQ_SCANS = 100;

    /** Nombre maximal d'avertissements détaillés dans {@code warnings}. */
    public static final int MAX_WARNINGS = 100;

    private static final int MAX_FILTER_CHARS = 400;
    private static final Set<String> DATA_READING_SCANS = Set.of(
            "Seq Scan", "Index Scan", "Index Only Scan", "Bitmap Heap Scan", "Tid Scan", "Tid Range Scan",
            "Sample Scan", "Foreign Scan");

    private final JsonMapper jsonMapper;

    /**
     * Crée le synthétiseur de plans.
     *
     * @param jsonMapper mapper Jackson utilisé pour construire la synthèse
     */
    public ExplainPlanSynthesizer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Synthétise la sortie JSON d'{@code EXPLAIN}.
     *
     * @param explainOutput sortie analysée de {@code EXPLAIN (FORMAT JSON)} : tableau contenant un
     *        objet plan, ou objet plan directement
     * @param analyze indique si la requête a été exécutée avec {@code ANALYZE}
     * @return la synthèse JSON du plan
     * @throws SpringLensException code {@link ErrorCodes#INVALID_EXPLAIN_OUTPUT} si la sortie est
     *         vide ou n'a pas la forme attendue
     */
    public ObjectNode synthesize(JsonNode explainOutput, boolean analyze) {
        JsonNode root = unwrapRoot(explainOutput);
        JsonNode plan = root.get("Plan");
        if (plan == null || !plan.isObject()) {
            throw new SpringLensException(ErrorCodes.INVALID_EXPLAIN_OUTPUT,
                    "EXPLAIN output does not contain a PostgreSQL query plan.",
                    "Make sure the query is a valid read-only SELECT statement.");
        }
        boolean hasActual = analyze && root.has("Execution Time");

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("analyze", analyze);

        Double planningTime = numberOrNull(root.get("Planning Time"));
        if (planningTime != null) {
            out.put("planningTimeMs", planningTime);
        }
        Double executionTime = hasActual ? numberOrNull(root.get("Execution Time")) : null;
        if (hasActual && executionTime != null) {
            out.put("executionTimeMs", executionTime);
        }

        Double startupCost = numberOrNull(plan.get("Startup Cost"));
        Double totalCost = numberOrNull(plan.get("Total Cost"));
        ObjectNode estimatedCost = out.putObject("estimatedCost");
        if (startupCost != null) {
            estimatedCost.put("startup", startupCost);
        }
        if (totalCost != null) {
            estimatedCost.put("total", totalCost);
        }
        Double planRows = numberOrNull(plan.get("Plan Rows"));
        if (planRows != null) {
            out.put("estimatedRows", Math.round(planRows));
        }

        ArrayNode seqScans = jsonMapper.createArrayNode();
        ArrayNode warnings = jsonMapper.createArrayNode();
        ArrayNode nodes = jsonMapper.createArrayNode();

        TraversalState state = new TraversalState(seqScans, warnings, nodes);
        Deque<NodeFrame> stack = new ArrayDeque<>();
        stack.push(new NodeFrame(plan, 0));
        while (!stack.isEmpty()) {
            NodeFrame frame = stack.pop();
            JsonNode node = frame.node();
            state.totalNodes++;
            if (nodes.size() < MAX_NODES) {
                nodes.add(compactNode(node, frame.depth(), hasActual));
            }
            String nodeType = textOrNull(node.get("Node Type"));
            if ("Seq Scan".equals(nodeType)) {
                collectSeqScan(node, hasActual, state);
            }
            if (hasActual && nodeType != null && DATA_READING_SCANS.contains(nodeType)) {
                Double actualRows = numberOrNull(node.get("Actual Rows"));
                Double actualLoops = numberOrNull(node.get("Actual Loops"));
                if (actualRows != null) {
                    double loops = actualLoops == null ? 1.0 : actualLoops;
                    state.rowsScanned += Math.round(actualRows * loops);
                }
            }
            JsonNode children = node.get("Plans");
            if (children != null && children.isArray()) {
                // Empiler en ordre inverse pour traiter le premier enfant d'abord (pré-ordre déterministe).
                for (int i = children.size() - 1; i >= 0; i--) {
                    JsonNode child = children.get(i);
                    if (child != null && child.isObject()) {
                        stack.push(new NodeFrame(child, frame.depth() + 1));
                    }
                }
            }
        }

        if (hasActual) {
            out.put("rowsScanned", state.rowsScanned);
            ObjectNode buffers = collectBuffers(plan);
            if (buffers != null) {
                out.set("buffers", buffers);
            }
        }
        out.set("seqScans", seqScans);
        out.put("seqScansTruncated", state.seqScanCount > MAX_SEQ_SCANS);
        out.put("seqScanCount", state.seqScanCount);
        out.set("warnings", warnings);
        out.put("warningsTruncated", state.warningCount > MAX_WARNINGS);
        out.set("nodes", nodes);
        out.put("nodesTruncated", state.totalNodes > MAX_NODES);
        out.put("nodeCount", state.totalNodes);
        return out;
    }

    private record NodeFrame(JsonNode node, int depth) {
    }

    private static final class TraversalState {
        final ArrayNode seqScans;
        final ArrayNode warnings;
        final ArrayNode nodes;
        long totalNodes;
        long rowsScanned;
        long seqScanCount;
        long warningCount;

        TraversalState(ArrayNode seqScans, ArrayNode warnings, ArrayNode nodes) {
            this.seqScans = seqScans;
            this.warnings = warnings;
            this.nodes = nodes;
        }
    }

    private JsonNode unwrapRoot(JsonNode explainOutput) {
        if (explainOutput == null || explainOutput.isNull() || explainOutput.isMissingNode()) {
            throw new SpringLensException(ErrorCodes.INVALID_EXPLAIN_OUTPUT, "EXPLAIN returned no output.");
        }
        JsonNode root = explainOutput;
        if (root.isArray()) {
            if (root.isEmpty()) {
                throw new SpringLensException(ErrorCodes.INVALID_EXPLAIN_OUTPUT, "EXPLAIN returned an empty JSON array.");
            }
            root = root.get(0);
        }
        if (root == null || !root.isObject()) {
            throw new SpringLensException(ErrorCodes.INVALID_EXPLAIN_OUTPUT, "EXPLAIN output has an unexpected JSON shape.");
        }
        return root;
    }

    private ObjectNode compactNode(JsonNode node, int depth, boolean hasActual) {
        ObjectNode out = jsonMapper.createObjectNode();
        String nodeType = textOrNull(node.get("Node Type"));
        if (nodeType != null) {
            out.put("nodeType", nodeType);
        }
        out.put("depth", depth);
        putIfNotNull(out, "relation", textOrNull(node.get("Relation Name")));
        putIfNotNull(out, "alias", textOrNull(node.get("Alias")));
        putIfNotNull(out, "indexName", textOrNull(node.get("Index Name")));
        putNumberIfPresent(out, "startupCost", node.get("Startup Cost"));
        putNumberIfPresent(out, "totalCost", node.get("Total Cost"));
        putNumberIfPresent(out, "planRows", node.get("Plan Rows"));
        putNumberIfPresent(out, "planWidth", node.get("Plan Width"));
        if (node.has("Filter")) {
            out.put("filter", truncate(textOrNull(node.get("Filter"))));
        }
        if (hasActual) {
            putNumberIfPresent(out, "actualStartupTime", node.get("Actual Startup Time"));
            putNumberIfPresent(out, "actualTotalTime", node.get("Actual Total Time"));
            putNumberIfPresent(out, "actualRows", node.get("Actual Rows"));
            putNumberIfPresent(out, "actualLoops", node.get("Actual Loops"));
            putNumberIfPresent(out, "rowsRemovedByFilter", node.get("Rows Removed by Filter"));
        }
        return out;
    }

    private void collectSeqScan(JsonNode node, boolean hasActual, TraversalState state) {
        state.seqScanCount++;
        String relation = textOrNull(node.get("Relation Name"));
        String alias = textOrNull(node.get("Alias"));
        Double planRows = numberOrNull(node.get("Plan Rows"));
        Double totalCost = numberOrNull(node.get("Total Cost"));
        Double actualRows = hasActual ? numberOrNull(node.get("Actual Rows")) : null;
        Double actualLoops = hasActual ? numberOrNull(node.get("Actual Loops")) : null;
        Double actualTotalTime = hasActual ? numberOrNull(node.get("Actual Total Time")) : null;

        if (state.seqScans.size() < MAX_SEQ_SCANS) {
            ObjectNode scan = jsonMapper.createObjectNode();
            putIfNotNull(scan, "relation", relation);
            putIfNotNull(scan, "alias", alias);
            putIfNotNull(scan, "filter", truncate(textOrNull(node.get("Filter"))));
            putNumberIfPresent(scan, "planRows", node.get("Plan Rows"));
            putNumberIfPresent(scan, "totalCost", node.get("Total Cost"));
            if (hasActual) {
                putNumberIfPresent(scan, "actualRows", node.get("Actual Rows"));
                putNumberIfPresent(scan, "actualLoops", node.get("Actual Loops"));
                putNumberIfPresent(scan, "actualTotalTime", node.get("Actual Total Time"));
                putNumberIfPresent(scan, "rowsRemovedByFilter", node.get("Rows Removed by Filter"));
            }
            state.seqScans.add(scan);
        }

        state.warningCount++;
        if (state.warnings.size() < MAX_WARNINGS) {
            StringBuilder warning = new StringBuilder("Seq Scan on '");
            warning.append(relation == null ? "?" : relation).append('\'');
            if (alias != null) {
                warning.append(" (alias ").append(alias).append(')');
            }
            if (hasActual && actualRows != null) {
                double loops = actualLoops == null ? 1.0 : actualLoops;
                warning.append(" read ").append(Math.round(actualRows * loops)).append(" rows");
                if (actualTotalTime != null) {
                    warning.append(" in ").append(actualTotalTime).append(" ms");
                }
            }
            else if (planRows != null) {
                warning.append(" is estimated to read ").append(Math.round(planRows)).append(" rows");
            }
            if (totalCost != null) {
                warning.append(" (cost ").append(totalCost).append(')');
            }
            warning.append("; consider an index on the filtered column(s) if this query is frequent.");
            state.warnings.add(warning.toString());
        }
    }

    private ObjectNode collectBuffers(JsonNode plan) {
        String[][] fields = {
                { "sharedHit", "Shared Hit Blocks" },
                { "sharedRead", "Shared Read Blocks" },
                { "sharedDirtied", "Shared Dirtied Blocks" },
                { "sharedWritten", "Shared Written Blocks" },
                { "localHit", "Local Hit Blocks" },
                { "localRead", "Local Read Blocks" },
                { "localDirtied", "Local Dirtied Blocks" },
                { "localWritten", "Local Written Blocks" },
                { "tempRead", "Temp Read Blocks" },
                { "tempWritten", "Temp Written Blocks" } };
        ObjectNode buffers = null;
        for (String[] field : fields) {
            JsonNode value = plan.get(field[1]);
            if (value != null && value.isNumber()) {
                if (buffers == null) {
                    buffers = jsonMapper.createObjectNode();
                }
                buffers.put(field[0], value.longValue());
            }
        }
        return buffers;
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= MAX_FILTER_CHARS) {
            return value;
        }
        return value.substring(0, MAX_FILTER_CHARS) + "...";
    }

}
