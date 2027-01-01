package dev.springlens.service.context;

import java.util.Locale;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;

/**
 * Sections of the Spring context inspectable by the {@code inspect_spring_context} tool.
 *
 * <p>Each constant associates the public name of the section (used in tool parameters
 * and in the Actuator path {@code /actuator/<id>}) with its internal projection.</p>
 */
public enum ContextSection {

    /** Bean definitions ({@code /actuator/beans}). */
    BEANS("beans"),
    /** Positive and negative auto-configuration conditions ({@code /actuator/conditions}). */
    CONDITIONS("conditions"),
    /** HTTP mappings exposed by the application ({@code /actuator/mappings}). */
    MAPPINGS("mappings"),
    /** Property sources and active profiles ({@code /actuator/env}). */
    ENV("env"),
    /** Flyway migrations ({@code /actuator/flyway}). */
    FLYWAY("flyway");

    private static final String HINT =
            "Use section=beans, conditions, mappings, env or flyway; add filter to narrow the result.";

    private final String id;

    ContextSection(String id) {
        this.id = id;
    }

    /**
     * Lowercase section identifier as exposed by the MCP tool and used in the Actuator URL.
     *
     * @return the section identifier ({@code beans}, {@code conditions}, {@code mappings},
     *         {@code env} or {@code flyway})
     */
    public String id() {
        return id;
    }

    /**
     * Parses the section requested by the MCP client. The comparison is case-insensitive
     * and ignores leading and trailing whitespace.
     *
     * @param raw raw value provided to the tool, possibly {@code null}
     * @return the corresponding section, never {@code null}
     * @throws SpringLensException code {@link ErrorCodes#INVALID_SECTION} if the section is
     *         missing or unknown
     */
    public static ContextSection parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_SECTION,
                    "Section is required (beans, conditions, mappings, env or flyway).", HINT);
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (ContextSection section : values()) {
            if (section.id.equals(normalized)) {
                return section;
            }
        }
        throw new SpringLensException(ErrorCodes.INVALID_SECTION,
                "Unsupported section '" + raw + "'. Expected one of: beans, conditions, mappings, env, flyway.", HINT);
    }
}
