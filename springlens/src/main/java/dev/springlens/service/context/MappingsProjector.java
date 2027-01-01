package dev.springlens.service.context;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.springlens.json.JsonNodes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Projette la réponse {@code /actuator/mappings} en une liste plate de mappings HTTP.
 *
 * <p>Actuator imbrique les mappings par contexte, par {@code RequestMappingHandlerMapping} puis
 * par handler ; la structure varie aussi selon la version de Spring Boot. Le projecteur parcourt
 * récursivement les objets et tableaux (profondeur maximale 6) et reconnaît une entrée de mapping
 * à la présence de {@code details}, {@code handlerMethod}, {@code handler}, {@code predicate} ou
 * {@code requestMappingConditions}. Les résultats sont triés par patterns, classe puis handler et
 * plafonnés à {@value #MAX_MAPPINGS} entrées.</p>
 */
public final class MappingsProjector {

    /** Nombre maximal de mappings retournés dans {@code mappings}. */
    public static final int MAX_MAPPINGS = 200;

    private static final int MAX_DEPTH = 6;
    private static final Pattern PREDICATE_ENTRY = Pattern.compile(
            "\\b(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS|TRACE)\\s+([^,\\]}\\s]+)");

    private final JsonMapper jsonMapper;

    /**
     * Crée un projecteur de mappings.
     *
     * @param jsonMapper mapper Jackson utilisé pour construire les nœuds de sortie
     */
    public MappingsProjector(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Projette le payload Actuator déjà masqué.
     *
     * @param root racine JSON de {@code /actuator/mappings}
     * @param filter filtre insensible à la casse déjà normalisé, ou {@code null}
     * @return le nœud {@code section=mappings} prêt à être sérialisé
     */
    public ObjectNode project(JsonNode root, String filter) {
        List<ObjectNode> matched = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, JsonNode> context : ActuatorPayload.objectEntries(root.get("contexts"))) {
            JsonNode mappings = context.getValue().get("mappings");
            List<MappingCandidate> candidates = new ArrayList<>();
            for (Map.Entry<String, JsonNode> provider : ActuatorPayload.objectEntries(mappings)) {
                collectMappingCandidates(provider.getValue(), candidates);
            }
            for (MappingCandidate candidate : candidates) {
                total++;
                if (!matchesLists(filter, candidate.patterns, candidate.methods)
                        && !ActuatorPayload.matches(filter, candidate.handler, candidate.handlerClass, candidate.predicate)) {
                    continue;
                }
                ObjectNode out = jsonMapper.createObjectNode();
                ArrayNode patterns = out.putArray("patterns");
                candidate.patterns.forEach(patterns::add);
                ArrayNode methods = out.putArray("methods");
                candidate.methods.forEach(methods::add);
                JsonNodes.putIfNotNull(out, "handler", candidate.handler);
                JsonNodes.putIfNotNull(out, "handlerClass", candidate.handlerClass);
                matched.add(out);
            }
        }
        matched.sort(Comparator
                .comparing((ObjectNode n) -> String.join(",", ActuatorPayload.stringList(n.get("patterns"))))
                .thenComparing(n -> n.path("handlerClass").asString(""))
                .thenComparing(n -> n.path("handler").asString("")));

        ObjectNode result = jsonMapper.createObjectNode();
        result.put("section", "mappings");
        ActuatorPayload.putFilter(result, filter);
        result.put("count", Math.min(matched.size(), MAX_MAPPINGS));
        result.put("totalCount", total);
        result.put("matchedCount", matched.size());
        result.put("truncated", matched.size() > MAX_MAPPINGS);
        ArrayNode mappingsNode = result.putArray("mappings");
        matched.stream().limit(MAX_MAPPINGS).forEach(mappingsNode::add);
        return result;
    }

    private record MappingCandidate(List<String> patterns, List<String> methods, String handler,
            String handlerClass, String predicate) {
    }

    private void collectMappingCandidates(JsonNode node, List<MappingCandidate> out) {
        collectMappingCandidates(node, out, 0);
    }

    private void collectMappingCandidates(JsonNode node, List<MappingCandidate> out, int depth) {
        if (node == null || depth > MAX_DEPTH) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode element : node) {
                if (element != null && element.isObject()) {
                    if (looksLikeMappingEntry(element)) {
                        out.add(parseMappingEntry(element));
                    }
                    else {
                        collectMappingCandidates(element, out, depth + 1);
                    }
                }
            }
            return;
        }
        if (node.isObject()) {
            if (looksLikeMappingEntry(node)) {
                out.add(parseMappingEntry(node));
                return;
            }
            for (Map.Entry<String, JsonNode> child : ActuatorPayload.objectEntries(node)) {
                collectMappingCandidates(child.getValue(), out, depth + 1);
            }
        }
    }

    private static boolean looksLikeMappingEntry(JsonNode node) {
        return node.has("details") || node.has("handlerMethod") || node.has("handler") || node.has("predicate")
                || node.has("requestMappingConditions");
    }

    private MappingCandidate parseMappingEntry(JsonNode entry) {
        JsonNode details = entry.get("details");
        JsonNode conditions = details == null ? null : details.get("requestMappingConditions");
        if (conditions == null) {
            conditions = entry.get("requestMappingConditions");
        }
        List<String> patterns = new ArrayList<>(ActuatorPayload.stringList(conditions == null ? null : conditions.get("patterns")));
        List<String> methods = new ArrayList<>(ActuatorPayload.stringList(conditions == null ? null : conditions.get("methods")));
        JsonNode handlerMethod = details == null ? null : details.get("handlerMethod");
        String handlerClass = null;
        String handlerName = null;
        if (handlerMethod != null && handlerMethod.isObject()) {
            handlerClass = ActuatorPayload.scalar(handlerMethod.get("className"));
            handlerName = ActuatorPayload.scalar(handlerMethod.get("name"));
        }
        String predicate = ActuatorPayload.scalar(entry.get("predicate"));
        String handler = ActuatorPayload.scalar(entry.get("handler"));
        if (handler == null && handlerMethod != null && handlerMethod.isObject()) {
            handler = ActuatorPayload.scalar(handlerMethod.get("descriptor"));
        }
        if ((handler == null || handler.isBlank()) && handlerClass != null) {
            handler = handlerName == null ? handlerClass : handlerClass + "#" + handlerName;
        }
        if ((handler == null || handler.isBlank()) && predicate != null) {
            handler = predicate;
        }
        if (patterns.isEmpty() && predicate != null) {
            Matcher matcher = PREDICATE_ENTRY.matcher(predicate);
            while (matcher.find()) {
                if (!methods.contains(matcher.group(1))) {
                    methods.add(matcher.group(1));
                }
                if (!patterns.contains(matcher.group(2))) {
                    patterns.add(matcher.group(2));
                }
            }
        }
        return new MappingCandidate(List.copyOf(patterns), List.copyOf(methods), handler, handlerClass, predicate);
    }

    @SafeVarargs
    private static boolean matchesLists(String filter, List<String>... lists) {
        if (filter == null) {
            return true;
        }
        for (List<String> list : lists) {
            if (list != null && ActuatorPayload.matches(filter, list.toArray(String[]::new))) {
                return true;
            }
        }
        return false;
    }
}
