package dev.springlens.client;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Analyse et valide le paramètre {@code headersJson} des outils de trace.
 *
 * <p>Le JSON doit être un objet dont les valeurs sont des scalaires (chaîne, nombre ou booléen).
 * Les noms de headers doivent être des jetons HTTP valides, les doublons insensibles à la casse
 * sont refusés, les headers pilotés par le client HTTP ({@code Host}, {@code Content-Length},
 * {@code Transfer-Encoding}...) sont interdits, et les valeurs sont bornées en taille et
 * interdites de tout caractère de contrôle (CTL {@code < 0x20}, y compris HTAB, et DEL
 * {@code 0x7f}) pour empêcher l'injection d'en-têtes.</p>
 *
 * <p>Les valeurs de headers ne sont jamais journalisées ni renvoyées au client MCP.</p>
 */
public final class HeadersParser {

    /** Nombre maximal de headers acceptés dans un appel. */
    public static final int MAX_HEADERS = 50;

    /** Longueur maximale d'une valeur de header. */
    public static final int MAX_HEADER_VALUE_LENGTH = 8 * 1024;

    /** Longueur maximale du document {@code headersJson} avant analyse. */
    public static final int MAX_HEADERS_JSON_LENGTH = 32 * 1024;

    private static final Pattern HEADER_NAME = Pattern.compile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$");

    /** Headers dont la valeur est contrôlée par le client HTTP et ne peut pas être surchargée. */
    private static final Set<String> RESTRICTED_HEADERS = Set.of(
            "host", "connection", "content-length", "expect", "upgrade", "transfer-encoding", "proxy-connection");

    private HeadersParser() {
    }

    /**
     * Analyse le JSON de headers et retourne une map ordonnée nom vers valeur.
     *
     * @param headersJson objet JSON de headers, ou {@code null}/vide pour aucun header
     * @param jsonMapper mapper Jackson utilisé pour lire le JSON
     * @return map modifiable des headers validés (ordre d'entrée conservé, noms originaux)
     * @throws SpringLensException codes {@link ErrorCodes#INVALID_HEADERS} ou
     *         {@link ErrorCodes#TOO_MANY_HEADERS} si le JSON ou un header est invalide
     */
    public static Map<String, String> parse(String headersJson, JsonMapper jsonMapper) {
        if (headersJson == null || headersJson.isBlank()) {
            return Map.of();
        }
        if (headersJson.length() > MAX_HEADERS_JSON_LENGTH) {
            throw new SpringLensException(ErrorCodes.INVALID_HEADERS,
                    "headersJson exceeds " + MAX_HEADERS_JSON_LENGTH + " characters.");
        }
        JsonNode root;
        try {
            root = jsonMapper.readTree(headersJson);
        }
        catch (JacksonException ex) {
            throw new SpringLensException(ErrorCodes.INVALID_HEADERS, "headersJson is not valid JSON.",
                    "Pass a JSON object of header names to string values, e.g. {\"Accept\":\"application/json\"}.");
        }
        if (root == null || !root.isObject()) {
            throw new SpringLensException(ErrorCodes.INVALID_HEADERS, "headersJson must be a JSON object.",
                    "Pass a JSON object of header names to string values, e.g. {\"Accept\":\"application/json\"}.");
        }
        if (root.properties().size() > MAX_HEADERS) {
            throw new SpringLensException(ErrorCodes.TOO_MANY_HEADERS,
                    "headersJson contains more than " + MAX_HEADERS + " headers.");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        Set<String> seenLowerCase = new HashSet<>();
        for (Map.Entry<String, JsonNode> entry : root.properties()) {
            String name = entry.getKey();
            JsonNode valueNode = entry.getValue();
            if (name == null || name.isBlank() || !HEADER_NAME.matcher(name).matches()) {
                throw new SpringLensException(ErrorCodes.INVALID_HEADERS, "Invalid header name in headersJson.",
                        "Header names may only contain HTTP token characters.");
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (RESTRICTED_HEADERS.contains(lower)) {
                throw new SpringLensException(ErrorCodes.INVALID_HEADERS,
                        "Header '" + name + "' cannot be set by SpringLens.",
                        "Host, Connection, Content-Length, Expect, Upgrade and Transfer-Encoding are controlled by the HTTP client.");
            }
            if (valueNode == null || valueNode.isNull()
                    || !(valueNode.isString() || valueNode.isNumber() || valueNode.isBoolean())) {
                throw new SpringLensException(ErrorCodes.INVALID_HEADERS,
                        "Header '" + name + "' must have a scalar value (string, number or boolean).");
            }
            String value = valueNode.isString() ? valueNode.stringValue() : valueNode.asString();
            if (value.length() > MAX_HEADER_VALUE_LENGTH) {
                throw new SpringLensException(ErrorCodes.INVALID_HEADERS,
                        "Header '" + name + "' exceeds " + MAX_HEADER_VALUE_LENGTH + " characters.");
            }
            for (int i = 0; i < value.length(); i++) {
                char ch = value.charAt(i);
                if (ch < 0x20 || ch == 0x7f) {
                    throw new SpringLensException(ErrorCodes.INVALID_HEADERS,
                            "Header '" + name + "' contains forbidden control characters.");
                }
            }
            if (!seenLowerCase.add(lower)) {
                throw new SpringLensException(ErrorCodes.INVALID_HEADERS,
                        "Duplicate header name (case-insensitive): '" + name + "'.");
            }
            headers.put(name, value);
        }
        return headers;
    }
}
