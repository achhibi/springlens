package dev.springlens.service;

import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.context.BeansProjector;
import dev.springlens.service.context.ConditionsProjector;
import dev.springlens.service.context.ContextSection;
import dev.springlens.service.context.EnvProjector;
import dev.springlens.service.context.FlywayProjector;
import dev.springlens.service.context.MappingsProjector;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code inspect_spring_context} tool.
 *
 * <p>The service orchestrates the common chain across all sections: section and filter validation,
 * reading the corresponding Actuator endpoint, <strong>masking secrets before any projection</strong>
 * (so that a secret value can never influence a filter or appear in the output), then delegation to
 * a dedicated projector per section:</p>
 * <ul>
 *   <li>{@link BeansProjector} — {@code /actuator/beans}</li>
 *   <li>{@link ConditionsProjector} — {@code /actuator/conditions}</li>
 *   <li>{@link MappingsProjector} — {@code /actuator/mappings}</li>
 *   <li>{@link EnvProjector} — {@code /actuator/env}</li>
 *   <li>{@link FlywayProjector} — {@code /actuator/flyway}</li>
 * </ul>
 *
 * <p>Each projector applies a case-insensitive substring filter, sorts its output deterministically
 * and applies its own cap with truncation signaling.</p>
 */
@Service
public class ContextInspectionService {

    private final ActuatorClient actuatorClient;
    private final BeansProjector beansProjector;
    private final ConditionsProjector conditionsProjector;
    private final MappingsProjector mappingsProjector;
    private final EnvProjector envProjector;
    private final FlywayProjector flywayProjector;

/**
 * Creates the context inspection service.
 *
 * @param actuatorClient target application's Actuator endpoints client
 * @param jsonMapper Jackson mapper used to construct JSON responses
 */
    public ContextInspectionService(ActuatorClient actuatorClient, JsonMapper jsonMapper) {
        this.actuatorClient = actuatorClient;
        this.beansProjector = new BeansProjector(jsonMapper);
        this.conditionsProjector = new ConditionsProjector(jsonMapper);
        this.mappingsProjector = new MappingsProjector(jsonMapper);
        this.envProjector = new EnvProjector(jsonMapper);
        this.flywayProjector = new FlywayProjector(jsonMapper);
    }

/**
 * Inspects a section of the target application's Spring context.
 *
 * @param section section name: {@code beans}, {@code conditions}, {@code mappings},
 *        {@code env} or {@code flyway} (case-insensitive)
 * @param filter case-insensitive substring filter, or {@code null}/empty to return everything
 * @return the compact JSON section response, with counters and truncation indicator
 * @throws SpringLensException code {@link ErrorCodes#INVALID_SECTION} if the section is
 *         absent or unknown, {@link ErrorCodes#FILTER_TOO_LONG} if the filter exceeds
 *         {@value ToolArguments#MAX_FILTER_LENGTH} characters, or an Actuator error
 *         propagated by {@link ActuatorClient}
 */
    public ObjectNode inspect(String section, String filter) {
        ContextSection contextSection = ContextSection.parse(section);
        String normalizedFilter = normalizeFilter(filter);

        JsonNode raw = actuatorClient.getJson("/" + contextSection.id());
        // Masquer AVANT toute projection ou filtrage : un secret ne doit jamais fuiter dans la sortie
        // ni révéler sa présence à travers un filtre.
        JsonNode masked = SecretMasker.maskNode(raw);
        return switch (contextSection) {
            case BEANS -> beansProjector.project(masked, normalizedFilter);
            case CONDITIONS -> conditionsProjector.project(masked, normalizedFilter);
            case MAPPINGS -> mappingsProjector.project(masked, normalizedFilter);
            case ENV -> envProjector.project(masked, normalizedFilter);
            case FLYWAY -> flywayProjector.project(masked, normalizedFilter);
        };
    }

    private static String normalizeFilter(String filter) {
        if (filter == null || filter.isBlank()) {
            return null;
        }
        String trimmed = filter.trim();
        if (trimmed.length() > ToolArguments.MAX_FILTER_LENGTH) {
            throw new SpringLensException(ErrorCodes.FILTER_TOO_LONG,
                    "Filter exceeds " + ToolArguments.MAX_FILTER_LENGTH + " characters.");
        }
        return trimmed;
    }
}
