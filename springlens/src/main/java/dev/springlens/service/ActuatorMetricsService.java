package dev.springlens.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.json.JsonNodes;
import dev.springlens.security.SecretMasker;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implémente l'outil {@code inspect_actuator_metrics} : liste les métriques Micrometer exposées
 * par {@code /actuator/metrics} ou détaille une métrique précise, avec filtrage optionnel par
 * tags.
 *
 * <p>Les noms de métriques et de tags sont validés par une liste blanche stricte avant
 * construction de l'URL ; aucun texte utilisateur n'est concaténé librement. Les valeurs
 * textuelles du payload Actuator sont masquées par {@link SecretMasker} avant projection et les
 * listes sont plafonnées.</p>
 */
@Service
public class ActuatorMetricsService {

    /** Nombre maximal de noms de métriques renvoyés. */
    public static final int MAX_NAMES = 300;

    /** Nombre maximal de tags acceptés dans {@code tagsJson}. */
    public static final int MAX_TAGS = 20;

    /** Nombre maximal de mesures renvoyées pour une métrique. */
    public static final int MAX_MEASUREMENTS = 50;

    /** Nombre maximal de tags disponibles renvoyés pour une métrique. */
    public static final int MAX_AVAILABLE_TAGS = 100;

    /** Nombre maximal de valeurs renvoyées par tag disponible. */
    public static final int MAX_AVAILABLE_TAG_VALUES = 200;

    /** Nombre maximal de noms de métriques renvoyés. */
    public static final int MAX_NAMES_RETURNED = 300;

    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_TAG_VALUE_LENGTH = 200;
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private final ActuatorClient actuatorClient;
    private final JsonMapper jsonMapper;

    /**
     * Crée le service d'inspection des métriques Actuator.
     *
     * @param actuatorClient client des endpoints Actuator
     * @param jsonMapper mapper Jackson utilisé pour analyser {@code tagsJson} et construire la réponse
     */
    public ActuatorMetricsService(ActuatorClient actuatorClient, JsonMapper jsonMapper) {
        this.actuatorClient = actuatorClient;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Liste les métriques disponibles ou détaille une métrique.
     *
     * @param metric nom de métrique optionnel (par exemple {@code http.server.requests}) ;
     *        {@code null} ou vide pour lister les noms disponibles
     * @param tagsJson objet JSON optionnel de tags ({@code {"uri":"/api/orders","method":"GET"}}),
     *        utilisable uniquement avec {@code metric}
     * @return la liste des noms ou le détail de la métrique
     * @throws SpringLensException code {@link ErrorCodes#INVALID_ARGUMENT} pour un nom ou des tags
     *         invalides, {@link ErrorCodes#METRIC_NOT_FOUND} si la métrique n'existe pas, ou une
     *         erreur Actuator générique
     */
    public ObjectNode inspect(String metric, String tagsJson) {
        String normalizedMetric = normalizeMetricName(metric);
        Map<String, String> tags = parseTags(tagsJson);
        if (normalizedMetric == null) {
            if (!tags.isEmpty()) {
                throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                        "tagsJson requires a metric name.",
                        "Provide metric (for example http.server.requests) together with tagsJson, or omit tagsJson to list metrics.");
            }
            return listMetrics();
        }
        return inspectMetric(normalizedMetric, tags);
    }

    private ObjectNode listMetrics() {
        JsonNode raw = SecretMasker.maskNode(actuatorClient.getJson("/metrics"));
        JsonNode namesNode = raw.get("names");
        if (namesNode == null || !namesNode.isArray()) {
            throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                    "Actuator metrics endpoint did not return a 'names' array.",
                    "Expose the metrics endpoint and make sure Micrometer is on the classpath.");
        }
        List<String> names = new ArrayList<>();
        for (JsonNode nameNode : namesNode) {
            String name = JsonNodes.scalarText(nameNode);
            if (name != null && !name.isBlank()) {
                names.add(ToolArguments.maskAndTruncate(name, MAX_NAME_LENGTH));
            }
        }
        names.sort(Comparator.naturalOrder());

        ObjectNode out = jsonMapper.createObjectNode();
        out.put("totalCount", names.size());
        out.put("count", Math.min(names.size(), MAX_NAMES));
        out.put("truncated", names.size() > MAX_NAMES);
        ArrayNode namesArray = out.putArray("names");
        names.stream().limit(MAX_NAMES).forEach(namesArray::add);
        return out;
    }

    private ObjectNode inspectMetric(String metric, Map<String, String> tags) {
        StringBuilder path = new StringBuilder("/metrics/").append(metric);
        if (!tags.isEmpty()) {
            path.append('?');
            boolean first = true;
            for (Map.Entry<String, String> tag : tags.entrySet()) {
                if (!first) {
                    path.append('&');
                }
                path.append("tag=").append(ToolArguments.encodeQueryValue(tag.getKey() + ":" + tag.getValue()));
                first = false;
            }
        }
        JsonNode raw;
        try {
            raw = actuatorClient.getJson(path.toString());
        }
        catch (SpringLensException ex) {
            if (ErrorCodes.ACTUATOR_ENDPOINT_NOT_FOUND.equals(ex.getCode())) {
                throw new SpringLensException(ErrorCodes.METRIC_NOT_FOUND,
                        "Metric '" + metric + "' was not found or is not exposed by Actuator (HTTP 404).",
                        "Call inspect_actuator_metrics without metric to list available metric names.");
            }
            throw ex;
        }
        JsonNode payload = SecretMasker.maskNode(raw);
        if (payload == null || !payload.isObject()) {
            throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                    "Actuator metric endpoint returned an unexpected payload.",
                    "Check the metric name and the target Actuator configuration.");
        }

        boolean truncated = false;
        ObjectNode out = jsonMapper.createObjectNode();
        String name = JsonNodes.scalarText(payload.get("name"));
        out.put("name", ToolArguments.maskAndTruncate(name == null || name.isBlank() ? metric : name, MAX_NAME_LENGTH));
        String description = JsonNodes.scalarText(payload.get("description"));
        if (description != null && !description.isBlank()) {
            out.put("description", ToolArguments.maskAndTruncate(description, 1_000));
        }
        String baseUnit = JsonNodes.scalarText(payload.get("baseUnit"));
        if (baseUnit != null && !baseUnit.isBlank()) {
            out.put("baseUnit", ToolArguments.maskAndTruncate(baseUnit, 100));
        }
        if (!tags.isEmpty()) {
            ObjectNode tagsNode = out.putObject("tags");
            tags.forEach((key, value) -> tagsNode.put(key, SecretMasker.isSensitiveKey(key)
                    ? SecretMasker.MASK : ToolArguments.maskAndTruncate(value, MAX_TAG_VALUE_LENGTH)));
        }

        ArrayNode measurements = out.putArray("measurements");
        JsonNode measurementsNode = payload.get("measurements");
        if (measurementsNode != null && measurementsNode.isArray()) {
            if (measurementsNode.size() > MAX_MEASUREMENTS) {
                truncated = true;
            }
            int count = 0;
            for (JsonNode measurement : measurementsNode) {
                if (count >= MAX_MEASUREMENTS) {
                    break;
                }
                if (!measurement.isObject()) {
                    continue;
                }
                ObjectNode item = measurements.addObject();
                String statistic = JsonNodes.scalarText(measurement.get("statistic"));
                if (statistic != null) {
                    item.put("statistic", ToolArguments.maskAndTruncate(statistic, 100));
                }
                JsonNode value = measurement.get("value");
                if (value != null && value.isNumber()) {
                    item.set("value", value);
                }
                else {
                    String text = JsonNodes.scalarText(value);
                    if (text != null) {
                        item.put("value", ToolArguments.maskAndTruncate(text, 200));
                    }
                }
                count++;
            }
        }

        JsonNode availableTags = payload.get("availableTags");
        if (availableTags != null && availableTags.isArray()) {
            if (availableTags.size() > MAX_AVAILABLE_TAGS) {
                truncated = true;
            }
            ArrayNode tagsArray = out.putArray("availableTags");
            int tagCount = 0;
            for (JsonNode tagNode : availableTags) {
                if (tagCount >= MAX_AVAILABLE_TAGS) {
                    break;
                }
                if (!tagNode.isObject()) {
                    continue;
                }
                ObjectNode tagOut = tagsArray.addObject();
                String tagName = JsonNodes.scalarText(tagNode.get("tag"));
                if (tagName != null) {
                    tagOut.put("tag", ToolArguments.maskAndTruncate(tagName, 100));
                }
                ArrayNode valuesArray = tagOut.putArray("values");
                JsonNode valuesNode = tagNode.get("values");
                if (valuesNode != null && valuesNode.isArray()) {
                    if (valuesNode.size() > MAX_AVAILABLE_TAG_VALUES) {
                        truncated = true;
                    }
                    boolean sensitiveTag = tagName != null && SecretMasker.isSensitiveKey(tagName);
                    int valueCount = 0;
                    for (JsonNode valueNode : valuesNode) {
                        if (valueCount >= MAX_AVAILABLE_TAG_VALUES) {
                            break;
                        }
                        String value = JsonNodes.scalarText(valueNode);
                        if (value != null) {
                            valuesArray.add(sensitiveTag ? SecretMasker.MASK
                                    : ToolArguments.maskAndTruncate(value, MAX_TAG_VALUE_LENGTH));
                            valueCount++;
                        }
                    }
                }
                tagCount++;
            }
        }
        out.put("truncated", truncated);
        return out;
    }

    private static String normalizeMetricName(String metric) {
        if (metric == null || metric.isBlank()) {
            return null;
        }
        String trimmed = metric.trim();
        if (trimmed.length() > MAX_NAME_LENGTH || !SAFE_NAME.matcher(trimmed).matches()) {
            throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                    "metric must contain only letters, digits, '.', '_' or '-' and be at most "
                            + MAX_NAME_LENGTH + " characters.",
                    "Use an exact metric name returned by inspect_actuator_metrics without metric.");
        }
        return trimmed;
    }

    private Map<String, String> parseTags(String tagsJson) {
        if (tagsJson == null || tagsJson.isBlank()) {
            return Map.of();
        }
        JsonNode tree;
        try {
            tree = jsonMapper.readTree(tagsJson);
        }
        catch (JacksonException ex) {
            throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                    "tagsJson is not valid JSON.",
                    "Pass a JSON object of tag names to string values, e.g. {\"uri\":\"/api/orders\"}.");
        }
        if (tree == null || !tree.isObject()) {
            throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                    "tagsJson must be a JSON object.",
                    "Pass a JSON object of tag names to string values, e.g. {\"uri\":\"/api/orders\"}.");
        }
        List<Map.Entry<String, JsonNode>> properties = new ArrayList<>(tree.properties());
        if (properties.size() > MAX_TAGS) {
            throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                    "tagsJson contains " + properties.size() + " tags; at most " + MAX_TAGS + " are accepted.");
        }
        Map<String, String> tags = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> property : properties) {
            String key = property.getKey();
            if (key == null || key.length() > 100 || !SAFE_NAME.matcher(key).matches()) {
                throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                        "Invalid metric tag name in tagsJson.",
                        "Tag names may contain only letters, digits, '.', '_' or '-' (max 100 characters).");
            }
            JsonNode valueNode = property.getValue();
            String value = JsonNodes.scalarText(valueNode);
            if (value == null || value.length() > MAX_TAG_VALUE_LENGTH || containsControl(value)) {
                throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                        "Invalid value for metric tag '" + key + "'.",
                        "Tag values must be scalar strings of at most " + MAX_TAG_VALUE_LENGTH
                                + " characters without control characters.");
            }
            tags.put(key, value);
        }
        return tags;
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                return true;
            }
        }
        return false;
    }
}