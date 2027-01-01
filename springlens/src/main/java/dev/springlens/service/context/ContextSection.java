package dev.springlens.service.context;

import java.util.Locale;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;

/**
 * Sections du contexte Spring inspectables par l'outil {@code inspect_spring_context}.
 *
 * <p>Chaque constante associe le nom public de la section (utilisé dans les paramètres de l'outil
 * et dans le chemin Actuator {@code /actuator/<id>}) à sa projection interne.</p>
 */
public enum ContextSection {

    /** Définitions de beans ({@code /actuator/beans}). */
    BEANS("beans"),
    /** Conditions d'auto-configuration positives et négatives ({@code /actuator/conditions}). */
    CONDITIONS("conditions"),
    /** Mappings HTTP exposés par l'application ({@code /actuator/mappings}). */
    MAPPINGS("mappings"),
    /** Sources de propriétés et profils actifs ({@code /actuator/env}). */
    ENV("env"),
    /** Migrations Flyway ({@code /actuator/flyway}). */
    FLYWAY("flyway");

    private static final String HINT =
            "Use section=beans, conditions, mappings, env or flyway; add filter to narrow the result.";

    private final String id;

    ContextSection(String id) {
        this.id = id;
    }

    /**
     * Identifiant minuscule de la section tel qu'exposé par l'outil MCP et utilisé dans l'URL
     * Actuator.
     *
     * @return l'identifiant de section ({@code beans}, {@code conditions}, {@code mappings},
     *         {@code env} ou {@code flyway})
     */
    public String id() {
        return id;
    }

    /**
     * Analyse la section demandée par le client MCP. La comparaison ignore la casse et les
     * espaces de début et de fin.
     *
     * @param raw valeur brute fournie à l'outil, éventuellement {@code null}
     * @return la section correspondante, jamais {@code null}
     * @throws SpringLensException code {@link ErrorCodes#INVALID_SECTION} si la section est
     *         absente ou inconnue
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
