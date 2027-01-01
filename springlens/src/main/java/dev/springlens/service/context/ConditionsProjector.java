package dev.springlens.service.context;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import dev.springlens.json.JsonNodes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Projette la réponse {@code /actuator/conditions} en conditions positives et négatives.
 *
 * <p>Le message exact d'Actuator (qui explique pourquoi une auto-configuration a été retenue ou
 * écartée) est conservé, tronqué à {@value #MAX_DESCRIPTION_CHARS} caractères. Chaque côté est
 * trié par source, condition puis message et plafonné à {@value #MAX_CONDITIONS_PER_SIDE}
 * entrées ; les compteurs portent sur la totalité des correspondances.</p>
 */
public final class ConditionsProjector {

    /** Nombre maximal de conditions retournées par côté (positif et négatif). */
    public static final int MAX_CONDITIONS_PER_SIDE = 100;

    /** Longueur maximale du message d'une condition. */
    public static final int MAX_DESCRIPTION_CHARS = 600;

    private final JsonMapper jsonMapper;

    /**
     * Crée un projecteur de conditions.
     *
     * @param jsonMapper mapper Jackson utilisé pour construire les nœuds de sortie
     */
    public ConditionsProjector(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Projette le payload Actuator déjà masqué.
     *
     * @param root racine JSON de {@code /actuator/conditions}
     * @param filter filtre insensible à la casse déjà normalisé, ou {@code null}
     * @return le nœud {@code section=conditions} prêt à être sérialisé
     */
    public ObjectNode project(JsonNode root, String filter) {
        List<ObjectNode> positive = new ArrayList<>();
        List<ObjectNode> negative = new ArrayList<>();
        for (Map.Entry<String, JsonNode> context : ActuatorPayload.objectEntries(root.get("contexts"))) {
            JsonNode ctx = context.getValue();
            for (Map.Entry<String, JsonNode> source : ActuatorPayload.objectEntries(ctx.get("positiveMatches"))) {
                for (JsonNode condition : ActuatorPayload.asEntries(source.getValue())) {
                    addCondition(positive, source.getKey(), condition, filter);
                }
            }
            for (Map.Entry<String, JsonNode> source : ActuatorPayload.objectEntries(ctx.get("negativeMatches"))) {
                JsonNode value = source.getValue();
                List<JsonNode> reasons = new ArrayList<>();
                if (value != null && value.isObject() && (value.has("notMatched") || value.has("matched"))) {
                    reasons.addAll(ActuatorPayload.asEntries(value.get("notMatched")));
                    if (reasons.isEmpty()) {
                        reasons.addAll(ActuatorPayload.asEntries(value.get("matched")));
                    }
                }
                else {
                    reasons.addAll(ActuatorPayload.asEntries(value));
                }
                for (JsonNode condition : reasons) {
                    addCondition(negative, source.getKey(), condition, filter);
                }
            }
        }
        Comparator<ObjectNode> order = Comparator
                .comparing((ObjectNode n) -> n.path("source").asString(""))
                .thenComparing(n -> n.path("condition").asString(""))
                .thenComparing(n -> n.path("message").asString(""));
        positive.sort(order);
        negative.sort(order);

        ObjectNode result = jsonMapper.createObjectNode();
        result.put("section", "conditions");
        ActuatorPayload.putFilter(result, filter);
        ObjectNode counts = result.putObject("counts");
        counts.put("positive", positive.size());
        counts.put("negative", negative.size());
        ObjectNode returned = result.putObject("returned");
        returned.put("positive", Math.min(positive.size(), MAX_CONDITIONS_PER_SIDE));
        returned.put("negative", Math.min(negative.size(), MAX_CONDITIONS_PER_SIDE));
        result.put("truncated", positive.size() > MAX_CONDITIONS_PER_SIDE || negative.size() > MAX_CONDITIONS_PER_SIDE);
        ArrayNode positiveNode = result.putArray("positiveMatches");
        positive.stream().limit(MAX_CONDITIONS_PER_SIDE).forEach(positiveNode::add);
        ArrayNode negativeNode = result.putArray("negativeMatches");
        negative.stream().limit(MAX_CONDITIONS_PER_SIDE).forEach(negativeNode::add);
        return result;
    }

    private void addCondition(List<ObjectNode> target, String source, JsonNode condition, String filter) {
        String conditionName = ActuatorPayload.scalar(condition == null ? null : condition.get("condition"));
        String message = ActuatorPayload.scalar(condition == null ? null : condition.get("message"));
        if (conditionName == null && message == null && condition != null && !condition.isObject()) {
            message = ActuatorPayload.scalar(condition);
        }
        // Le filtre porte sur le message complet : un motif situé après la limite d'affichage doit
        // tout de même sélectionner la condition, puis le message est tronqué pour la sortie.
        if (!ActuatorPayload.matches(filter, source, conditionName, message)) {
            return;
        }
        String displayedMessage = message;
        if (displayedMessage != null && displayedMessage.length() > MAX_DESCRIPTION_CHARS) {
            displayedMessage = displayedMessage.substring(0, MAX_DESCRIPTION_CHARS) + "...";
        }
        ObjectNode out = jsonMapper.createObjectNode();
        out.put("source", source);
        JsonNodes.putIfNotNull(out, "condition", conditionName);
        out.put("message", displayedMessage == null ? "" : displayedMessage);
        target.add(out);
    }
}
