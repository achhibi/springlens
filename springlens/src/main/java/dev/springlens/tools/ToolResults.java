package dev.springlens.tools;

import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Sérialise les résultats des outils MCP en JSON compact et convertit les erreurs en un objet
 * stable {@code {"error":"CODE","message":"...","hint":"..."}}.
 *
 * <p>Les exceptions inattendues sont journalisées sur {@code stderr} et ne sont jamais renvoyées
 * avec une trace de pile ni des détails internes. C'est le seul endroit où les erreurs métier ou
 * internes sont transformées en réponse JSON pour le client MCP.</p>
 */
public final class ToolResults {

    private static final Logger log = LoggerFactory.getLogger(ToolResults.class);

    private ToolResults() {
    }

    /**
     * Exécute une action d'outil et sérialise son résultat, ou convertit une exception en objet
     * d'erreur JSON.
     *
     * @param jsonMapper mapper Jackson utilisé pour produire le JSON
     * @param toolName nom public de l'outil (journalisé uniquement en cas d'erreur inattendue)
     * @param action action retournant le nœud ou l'objet à sérialiser
     * @return le JSON compact du résultat ou de l'erreur, jamais {@code null}
     */
    public static String run(JsonMapper jsonMapper, String toolName, Supplier<Object> action) {
        try {
            Object result = action.get();
            return jsonMapper.writeValueAsString(result);
        }
        catch (SpringLensException ex) {
            return errorJson(jsonMapper, ex.getCode(), ex.getMessage(), ex.getHint());
        }
        catch (Exception ex) {
            log.error("Unexpected error in MCP tool '{}'", toolName, ex);
            return errorJson(jsonMapper, ErrorCodes.INTERNAL_ERROR,
                    "Unexpected internal error while running " + toolName + "; see SpringLens stderr logs.", null);
        }
    }

    /**
     * Construit l'objet JSON d'erreur standard des outils.
     *
     * @param jsonMapper mapper Jackson utilisé pour créer le nœud
     * @param code code d'erreur stable (voir {@link ErrorCodes}) ; {@link ErrorCodes#ERROR} si
     *        {@code null}
     * @param message message factuel ; valeur générique si {@code null}
     * @param hint piste d'action optionnelle, omise si {@code null} ou blanche
     * @return le JSON compact de l'erreur
     */
    public static String errorJson(JsonMapper jsonMapper, String code, String message, String hint) {
        ObjectNode error = jsonMapper.createObjectNode();
        error.put("error", code == null ? ErrorCodes.ERROR : code);
        error.put("message", message == null ? "Unexpected error." : message);
        if (hint != null && !hint.isBlank()) {
            error.put("hint", hint);
        }
        return jsonMapper.writeValueAsString(error);
    }
}
