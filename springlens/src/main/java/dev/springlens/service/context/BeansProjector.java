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
 * Projette la réponse {@code /actuator/beans} en une liste compacte de beans.
 *
 * <p>Chaque bean est réduit à son nom, son type, son scope, ses alias, ses dépendances et sa
 * ressource d'origine. Les beans sont triés par nom, filtrés sans tenir compte de la casse sur
 * l'ensemble de ces champs, puis plafonnés à {@value #MAX_BEANS} entrées.</p>
 */
public final class BeansProjector {

    /** Nombre maximal de beans retournés dans {@code beans}. */
    public static final int MAX_BEANS = 300;

    private final JsonMapper jsonMapper;

    /**
     * Crée un projecteur de beans.
     *
     * @param jsonMapper mapper Jackson utilisé pour construire les nœuds de sortie
     */
    public BeansProjector(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Projette le payload Actuator déjà masqué.
     *
     * @param root racine JSON de {@code /actuator/beans} (masquée par {@code SecretMasker})
     * @param filter filtre insensible à la casse déjà normalisé, ou {@code null}
     * @return le nœud {@code section=beans} prêt à être sérialisé
     */
    public ObjectNode project(JsonNode root, String filter) {
        List<ObjectNode> matched = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, JsonNode> context : ActuatorPayload.objectEntries(root.get("contexts"))) {
            JsonNode beans = context.getValue().get("beans");
            for (Map.Entry<String, JsonNode> beanEntry : ActuatorPayload.objectEntries(beans)) {
                total++;
                String name = beanEntry.getKey();
                JsonNode bean = beanEntry.getValue();
                String type = ActuatorPayload.scalar(bean.get("type"));
                String scope = ActuatorPayload.scalar(bean.get("scope"));
                String resource = ActuatorPayload.scalar(bean.get("resource"));
                List<String> aliases = ActuatorPayload.stringList(bean.get("aliases"));
                List<String> dependencies = ActuatorPayload.stringList(bean.get("dependencies"));
                if (!ActuatorPayload.matches(filter, name, type, scope, resource, String.join(" ", aliases),
                        String.join(" ", dependencies))) {
                    continue;
                }
                ObjectNode out = jsonMapper.createObjectNode();
                out.put("name", name);
                JsonNodes.putIfNotNull(out, "type", type);
                JsonNodes.putIfNotNull(out, "scope", scope);
                ArrayNode aliasesNode = out.putArray("aliases");
                aliases.forEach(aliasesNode::add);
                ArrayNode dependenciesNode = out.putArray("dependencies");
                dependencies.forEach(dependenciesNode::add);
                JsonNodes.putIfNotNull(out, "resource", resource);
                matched.add(out);
            }
        }
        matched.sort(Comparator.comparing(node -> node.path("name").asString("")));

        ObjectNode result = jsonMapper.createObjectNode();
        result.put("section", "beans");
        ActuatorPayload.putFilter(result, filter);
        result.put("count", Math.min(matched.size(), MAX_BEANS));
        result.put("totalCount", total);
        result.put("matchedCount", matched.size());
        result.put("truncated", matched.size() > MAX_BEANS);
        ArrayNode beansNode = result.putArray("beans");
        matched.stream().limit(MAX_BEANS).forEach(beansNode::add);
        return result;
    }
}
