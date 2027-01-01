package dev.springlens.service.context;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.springlens.json.JsonNodes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Projette la réponse {@code /actuator/flyway} en liste de migrations.
 *
 * <p>Supporte les deux formes connues du payload : {@code contexts.<contexte>.flywayBeans.<bean>.migrations}
 * et, pour les versions antérieures, {@code flywayBeans} à la racine. Le compteur {@code failed}
 * et le compteur total portent sur toutes les migrations, avant filtrage et plafonnement à
 * {@value #MAX_MIGRATIONS} entrées.</p>
 */
public final class FlywayProjector {

    /** Nombre maximal de migrations retournées dans {@code migrations}. */
    public static final int MAX_MIGRATIONS = 200;

    private final JsonMapper jsonMapper;

    /**
     * Crée un projecteur Flyway.
     *
     * @param jsonMapper mapper Jackson utilisé pour construire les nœuds de sortie
     */
    public FlywayProjector(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * Projette le payload Actuator déjà masqué.
     *
     * @param root racine JSON de {@code /actuator/flyway}
     * @param filter filtre insensible à la casse déjà normalisé, ou {@code null}
     * @return le nœud {@code section=flyway} prêt à être sérialisé
     */
    public ObjectNode project(JsonNode root, String filter) {
        List<JsonNode> all = new ArrayList<>();
        JsonNode contexts = root.get("contexts");
        if (contexts != null && contexts.isObject()) {
            for (Map.Entry<String, JsonNode> context : contexts.properties()) {
                JsonNode flywayBeans = context.getValue() == null ? null : context.getValue().get("flywayBeans");
                collectFlywayMigrations(flywayBeans, all);
            }
        }
        // Repli sur l'ancienne forme racine si les contextes n'ont fourni aucune migration
        // exploitable ; si les deux formes coexistent, les contextes priment pour éviter les doublons.
        if (all.isEmpty() && root.has("flywayBeans")) {
            collectFlywayMigrations(root.get("flywayBeans"), all);
        }

        int failedCount = 0;
        List<ObjectNode> matched = new ArrayList<>();
        for (JsonNode node : all) {
            String state = ActuatorPayload.scalar(node.get("state"));
            if (state != null && state.toUpperCase(Locale.ROOT).startsWith("FAILED")) {
                failedCount++;
            }
            String version = ActuatorPayload.scalar(node.get("version"));
            String description = ActuatorPayload.scalar(node.get("description"));
            String script = ActuatorPayload.scalar(node.get("script"));
            String type = ActuatorPayload.scalar(node.get("type"));
            String installedBy = ActuatorPayload.scalar(node.get("installedBy"));
            String installedOn = ActuatorPayload.scalar(node.get("installedOn"));
            if (!ActuatorPayload.matches(filter, version, description, script, type, state, installedBy, installedOn)) {
                continue;
            }
            ObjectNode out = jsonMapper.createObjectNode();
            JsonNodes.putIfNotNull(out, "version", version);
            JsonNodes.putIfNotNull(out, "description", description);
            JsonNodes.putIfNotNull(out, "script", script);
            JsonNodes.putIfNotNull(out, "type", type);
            JsonNodes.putIfNotNull(out, "state", state);
            JsonNodes.putIfNotNull(out, "installedBy", installedBy);
            JsonNodes.putIfNotNull(out, "installedOn", installedOn);
            JsonNode executionTime = node.get("executionTime");
            if (executionTime != null && executionTime.isNumber()) {
                out.set("executionTime", executionTime);
            }
            JsonNode installedRank = node.get("installedRank");
            if (installedRank != null && installedRank.isNumber()) {
                out.set("installedRank", installedRank);
            }
            matched.add(out);
        }

        ObjectNode result = jsonMapper.createObjectNode();
        result.put("section", "flyway");
        ActuatorPayload.putFilter(result, filter);
        ObjectNode counts = result.putObject("counts");
        counts.put("migrations", all.size());
        counts.put("failed", failedCount);
        result.put("matchedCount", matched.size());
        result.put("count", Math.min(matched.size(), MAX_MIGRATIONS));
        result.put("truncated", matched.size() > MAX_MIGRATIONS);
        ArrayNode migrations = result.putArray("migrations");
        matched.stream().limit(MAX_MIGRATIONS).forEach(migrations::add);
        return result;
    }

    private static void collectFlywayMigrations(JsonNode flywayBeans, List<JsonNode> out) {
        for (Map.Entry<String, JsonNode> bean : ActuatorPayload.objectEntries(flywayBeans)) {
            JsonNode migrations = bean.getValue() == null ? null : bean.getValue().get("migrations");
            for (JsonNode migration : ActuatorPayload.arrayElements(migrations)) {
                if (migration != null && migration.isObject()) {
                    out.add(migration);
                }
            }
        }
    }
}
