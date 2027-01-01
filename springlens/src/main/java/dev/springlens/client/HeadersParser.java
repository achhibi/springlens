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
 * Parses and validates the {@code headersJson} parameter for trace tools.
 *
 * <p>The JSON must be an object with scalar values (string, number, or boolean).
 * Header names must be valid HTTP tokens, case-insensitive duplicates are rejected,
 * headers controlled by the HTTP client ({@code Host}, {@code Content-Length},
 * {@code Transfer-Encoding}...) are forbidden, and values are size-bounded and
 * forbidden to contain control characters (CTL {@code < 0x20}, including HTAB, and DEL
 * {@code 0x7f}) to prevent header injection.</p>
 *
 * <p>Header values are never logged nor returned to the MCP client.</p>
 */
public final class HeadersParser {

    /** Maximum number of headers accepted in a single call. */
    public static final int MAX_HEADERS = 50;

    /** Maximum length of a header value. */
    public static final int MAX_HEADER_VALUE_LENGTH = 8 * 1024;

    /** Maximum length of the {@code headersJson} document before parsing. */
    public static final int MAX_HEADERS_JSON_LENGTH = 32 * 1024;

    private static final Pattern HEADER_NAME = Pattern.compile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$");

    /** Headers whose values are controlled by the HTTP client and cannot be overridden. */
    private static final Set<String> RESTRICTED_HEADERS = Set.of(
            "host", "connection", "content-length", "expect", "upgrade", "transfer-encoding", "proxy-connection");

    private HeadersParser() {
    }

    /**
     * Parses the headers JSON and returns an ordered map of name to value.
     *
     * @param headersJson headers JSON object, or {@code null}/empty for no headers
     * @param jsonMapper Jackson mapper used to read the JSON
     * @return mutable map of validated headers (insertion order preserved, original names)
     * @throws SpringLensException codes {@link ErrorCodes#INVALID_HEADERS} or
     *         {@link ErrorCodes#TOO_MANY_HEADERS} if JSON or headers are invalid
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
