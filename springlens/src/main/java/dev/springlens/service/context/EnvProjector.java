package dev.springlens.service.context;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.springlens.json.JsonNodes;
import dev.springlens.security.SecretMasker;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Projette la réponse {@code /actuator/env} en propriétés aplaties et profils actifs.
 *
 * <p>Le payload est déjà masqué par {@link SecretMasker#maskNode(JsonNode)} avant d'arriver ici ;
 * le projecteur refait néanmoins un masquage par clé sensible et par texte de la source, de
 * l'origine, de la valeur affichable et des valeurs composites <strong>avant</strong> le filtrage
 * et avant l'écriture, pour qu'un filtre ne puisse jamais révéler un secret même si le
 * projecteur est appelé directement. Les propriétés sont triées par clé dans chaque source,
 * filtrées sur la source, la clé, la valeur affichable et l'origine, puis plafonnées à
 * {@value #MAX_PROPERTIES} entrées.</p>
 */
public final class EnvProjector {

    /** Nombre maximal de propriétés retournées dans {@code properties}. */
    public static final int MAX_PROPERTIES = 300;

    private final JsonMapper jsonMapper;

    /**
     * Crée un projecteur d'environnement.
     *
     * @param jsonMapper mapper Jackson utilisé pour construire les nœuds de sortie
     */
    public EnvProjector(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Projette le payload Actuator déjà masqué.
     *
     * @param root racine JSON de {@code /actuator/env}
     * @param filter filtre insensible à la casse déjà normalisé, ou {@code null}
     * @return le nœud {@code section=env} prêt à être sérialisé
     */
    public ObjectNode project(JsonNode root, String filter) {
        List<ObjectNode> matched = new ArrayList<>();
        int total = 0;
        for (JsonNode source : ActuatorPayload.arrayElements(root.get("propertySources"))) {
            String sourceName = SecretMasker.maskText(ActuatorPayload.scalar(source.get("name")));
            JsonNode properties = source.get("properties");
            List<Map.Entry<String, JsonNode>> entries = new ArrayList<>(ActuatorPayload.objectEntries(properties));
            entries.sort(Map.Entry.comparingByKey());
            for (Map.Entry<String, JsonNode> property : entries) {
                total++;
                String key = property.getKey();
                JsonNode descriptor = property.getValue();
                JsonNode valueNode = descriptor != null && descriptor.isObject() ? descriptor.get("value") : descriptor;
                JsonNode safeValueNode = valueNode == null ? null : SecretMasker.maskNode(valueNode);
                String origin = SecretMasker.maskText(descriptor != null && descriptor.isObject()
                        ? ActuatorPayload.scalar(descriptor.get("origin")) : null);
                boolean sensitiveKey = SecretMasker.isSensitiveKey(key);
                String displayValue = sensitiveKey ? SecretMasker.MASK
                        : SecretMasker.maskText(ActuatorPayload.scalar(safeValueNode));
                if (!ActuatorPayload.matches(filter, sourceName, key, displayValue, origin)) {
                    continue;
                }
                ObjectNode out = jsonMapper.createObjectNode();
                JsonNodes.putIfNotNull(out, "source", sourceName);
                out.put("key", key);
                if (sensitiveKey) {
                    out.put("value", SecretMasker.MASK);
                }
                else if (safeValueNode == null || safeValueNode.isNull() || safeValueNode.isMissingNode()) {
                    out.putNull("value");
                }
                else if (safeValueNode.isString()) {
                    out.put("value", SecretMasker.maskText(safeValueNode.stringValue()));
                }
                else if (safeValueNode.isNumber() || safeValueNode.isBoolean()) {
                    out.set("value", safeValueNode);
                }
                else {
                    out.put("value", SecretMasker.maskText(safeValueNode.toString()));
                }
                JsonNodes.putIfNotNull(out, "origin", origin);
                matched.add(out);
            }
        }

        ObjectNode result = jsonMapper.createObjectNode();
        result.put("section", "env");
        ActuatorPayload.putFilter(result, filter);
        ArrayNode activeProfiles = result.putArray("activeProfiles");
        ActuatorPayload.stringList(root.get("activeProfiles")).forEach(activeProfiles::add);
        ArrayNode defaultProfiles = result.putArray("defaultProfiles");
        ActuatorPayload.stringList(root.get("defaultProfiles")).forEach(defaultProfiles::add);
        result.put("count", Math.min(matched.size(), MAX_PROPERTIES));
        result.put("totalCount", total);
        result.put("matchedCount", matched.size());
        result.put("truncated", matched.size() > MAX_PROPERTIES);
        ArrayNode propertiesNode = result.putArray("properties");
        matched.stream().limit(MAX_PROPERTIES).forEach(propertiesNode::add);
        return result;
    }
}
