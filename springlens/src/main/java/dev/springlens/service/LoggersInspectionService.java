package dev.springlens.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.json.JsonNodes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implémente l'outil {@code inspect_loggers} : liste les loggers connus d'Actuator avec leur
 * niveau configuré (explicite ou {@code null} si hérité) et leur niveau effectif.
 *
 * <p>Le filtrage porte sur le nom du logger et {@code onlyConfigured} ne conserve que les
 * loggers surchargés explicitement. La sortie est triée par nom et plafonnée à
 * {@value #MAX_LOGGERS} entrées.</p>
 */
@Service
public class LoggersInspectionService {

    /** Nombre maximal de loggers renvoyés. */
    public static final int MAX_LOGGERS = 300;

    private final ActuatorClient actuatorClient;
    private final JsonMapper jsonMapper;

    /**
     * Crée le service d'inspection des loggers.
     *
     * @param actuatorClient client des endpoints Actuator
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse
     */
    public LoggersInspectionService(ActuatorClient actuatorClient, JsonMapper jsonMapper) {
        this.actuatorClient = actuatorClient;
        this.jsonMapper = jsonMapper;
    }

    private record LoggerInfo(String name, String configuredLevel, String effectiveLevel) {
    }

    /**
     * Inspecte les niveaux de loggers exposés par Actuator.
     *
     * @param filter filtre optionnel insensible à la casse sur le nom du logger
     * @param onlyConfigured {@code true} pour ne retourner que les loggers avec un
     *        {@code configuredLevel} explicite
     * @return la réponse JSON compacte (compteurs et loggers triés)
     * @throws SpringLensException code {@link ErrorCodes#FILTER_TOO_LONG},
     *         {@link ErrorCodes#ACTUATOR_INVALID_RESPONSE} ou une erreur Actuator générique
     */
    public ObjectNode inspect(String filter, Boolean onlyConfigured) {
        String normalizedFilter = ToolArguments.optionalFilter(filter, ToolArguments.MAX_FILTER_LENGTH);
        boolean configuredOnly = ToolArguments.defaultBoolean(onlyConfigured, false);

        // Ne pas masquer l'arbre entier par SecretMasker.maskNode : les clés de l'objet
        // "loggers" sont des noms de logger et un nom contenant « token » ferait remplacer tout
        // le descripteur (niveaux inclus) par MASK. Les noms sont masqués à la projection.
        JsonNode raw = actuatorClient.getJson("/loggers");
        JsonNode loggersNode = raw == null ? null : raw.get("loggers");
        if (loggersNode == null || !loggersNode.isObject()) {
            throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                    "Actuator loggers endpoint did not return a 'loggers' object.",
                    "Expose the loggers endpoint in the target application.");
        }
        List<LoggerInfo> all = new ArrayList<>();
        for (Map.Entry<String, JsonNode> property : loggersNode.properties()) {
            String name = property.getKey();
            JsonNode descriptor = property.getValue();
            String configured = descriptor != null && descriptor.isObject()
                    ? normalizeLevel(JsonNodes.scalarText(descriptor.get("configuredLevel"))) : null;
            String effective = descriptor != null && descriptor.isObject()
                    ? normalizeLevel(JsonNodes.scalarText(descriptor.get("effectiveLevel"))) : null;
            all.add(new LoggerInfo(name, configured, effective));
        }
        all.sort(Comparator.comparing(LoggerInfo::name));

        List<LoggerInfo> matched = new ArrayList<>();
        for (LoggerInfo logger : all) {
            if (configuredOnly && logger.configuredLevel() == null) {
                continue;
            }
            if (normalizedFilter != null
                    && !logger.name().toLowerCase(Locale.ROOT).contains(normalizedFilter.toLowerCase(Locale.ROOT))) {
                continue;
            }
            matched.add(logger);
        }

        ObjectNode out = jsonMapper.createObjectNode();
        JsonNodes.putIfNotNull(out, "filter", normalizedFilter);
        out.put("onlyConfigured", configuredOnly);
        out.put("totalCount", all.size());
        out.put("matchedCount", matched.size());
        int returned = Math.min(matched.size(), MAX_LOGGERS);
        out.put("count", returned);
        out.put("truncated", matched.size() > MAX_LOGGERS);
        ArrayNode loggersArray = out.putArray("loggers");
        for (int i = 0; i < returned; i++) {
            LoggerInfo logger = matched.get(i);
            ObjectNode item = loggersArray.addObject();
            item.put("name", ToolArguments.maskAndTruncate(logger.name(), 300));
            JsonNodes.putNullableText(item, "configuredLevel", logger.configuredLevel());
            JsonNodes.putNullableText(item, "effectiveLevel", logger.effectiveLevel());
        }
        return out;
    }

    private static String normalizeLevel(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }
}
