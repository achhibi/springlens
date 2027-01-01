package dev.springlens.security;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Masks sensitive values in Actuator payloads, headers and free text.
 *
 * <p>Main rule: any key containing (case-insensitively) one of the keywords
 * {@code password}, {@code secret}, {@code token}, {@code key}, {@code credential}, {@code auth},
 * {@code jwt} or {@code cookie} has its value replaced by {@link #MASK}. The test is
 * intentionally a substring test: it may mask too much, but never too little.</p>
 *
 * <p>Free text is also cleaned: identifiers in a URL
 * ({@code scheme://user:pass@host}), authentication headers {@code Bearer}/{@code Basic} and
 * key=value / key: value pairs (including JSON) are replaced. Methods in this class
 * never modify their inputs.</p>
 */
public final class SecretMasker {

    /** Replacement value for any sensitive data. */
    public static final String MASK = "***MASKED***";

    private static final List<String> SENSITIVE_KEYWORDS = List.of(
            "password", "secret", "token", "key", "credential", "auth", "jwt", "cookie");

    private static final Pattern URL_CREDENTIALS = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://)([^/\\s:@]+):([^/\\s@]+)@");

    private static final Pattern AUTH_SCHEME = Pattern.compile(
            "(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+");

    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)([\"']?)(password|passwd|secret|token|api[_-]?key|access[_-]?key|client[_-]?secret"
                    + "|authorization|proxy-authorization|cookie|set-cookie|jwt|credential|auth)\\1"
                    + "(\\s*[:=]\\s*)(?:\"[^\"]*\"|'[^']*'|(?:Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+|[^\\s,;&}]+)");

    /**
     * Naked JSON Web Token (header and payload are base64url JSON objects, hence the {@code eyJ} prefix); the
     * signature may be empty ({@code alg=none}).
     */
    private static final Pattern JWT = Pattern.compile(
            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");

    /**
     * Well-known API key formats recognisable without a key name: OpenAI/Anthropic style {@code sk-...}, GitHub
     * tokens ({@code ghp_}, {@code gho_}, {@code ghu_}, {@code ghs_}, {@code ghr_}, {@code github_pat_}), AWS access
     * key ids ({@code AKIA} + 16 characters) and Slack tokens ({@code xoxb-}, {@code xoxp-}...). Minimum lengths
     * avoid masking ordinary words such as {@code sk-SE}.
     */
    private static final Pattern API_KEY = Pattern.compile(
            "(?<![A-Za-z0-9_-])(?:sk-[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}"
                    + "|AKIA[0-9A-Z]{16}|xox[abposr]-[A-Za-z0-9-]{10,})(?![A-Za-z0-9_-])");

    private SecretMasker() {
    }

/**
 * Indicates whether a key is considered sensitive (case-insensitive substring test on
 * {@code password}, {@code secret}, {@code token}, {@code key}, {@code credential},
 * {@code auth}, {@code jwt}, {@code cookie}).
 *
 * @param key key or header name, possibly {@code null}
 * @return {@code true} if the key should be masked
 */
    public static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (String keyword : SENSITIVE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

/**
 * Masks a string-keyed map (headers, environment properties...) and returns a new map.
 * Sensitive key values are replaced en bloc; other values are recursively masked
 * (map, list, array) and their text cleaned.
 *
 * @param map map to mask, possibly {@code null}
 * @return a new ordered map (never {@code null}, empty if the input is null)
 */
    public static Map<String, Object> maskMap(Map<String, ?> map) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (map == null) {
            return result;
        }
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            String key = entry.getKey() == null ? "null" : String.valueOf(entry.getKey());
            if (isSensitiveKey(key)) {
                result.put(key, MASK);
            }
            else {
                result.put(key, maskValue(entry.getValue()));
            }
        }
        return result;
    }

    /**
     * Alias of {@link #maskMap(Map)} with an explicit name for HTTP headers.
     *
     * @param headers headers to mask, possibly {@code null}
     * @return a new masked map
     */
    public static Map<String, Object> maskHeaders(Map<String, ?> headers) {
        return maskMap(headers);
    }

/**
 * Recursively masks an arbitrary value: map (sensitive keys replaced), iterable,
 * Java array (converted to list), string (via {@link #maskText(String)}). Other types
 * (numbers, booleans...) are returned as-is. The input is never modified.
 *
 * @param value value to mask, possibly {@code null}
 * @return the masked copy
 */
    public static Object maskValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null ? "null" : String.valueOf(entry.getKey());
                if (isSensitiveKey(key)) {
                    result.put(key, MASK);
                }
                else {
                    result.put(key, maskValue(entry.getValue()));
                }
            }
            return result;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> result = new ArrayList<>();
            for (Object item : iterable) {
                result.add(maskValue(item));
            }
            return result;
        }
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            List<Object> result = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                result.add(maskValue(Array.get(value, i)));
            }
            return result;
        }
        if (value instanceof String text) {
            return maskText(text);
        }
        return value;
    }

/**
 * Returns a deep copy of the JSON tree with all sensitive keys masked and
 * text values (strings, objects and nested arrays) cleaned by
 * {@link #maskText(String)}. The input node is never modified.
 *
 * @param node JSON root, possibly {@code null}
 * @return the masked copy, or {@code null} if the input is null
 */
    public static JsonNode maskNode(JsonNode node) {
        if (node == null) {
            return null;
        }
        JsonNode copy = node.deepCopy();
        return maskNodeInPlace(copy);
    }

    private static JsonNode maskNodeInPlace(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isString()) {
            String original = node.stringValue();
            String masked = maskText(original);
            return masked.equals(original) ? node : StringNode.valueOf(masked);
        }
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            List<String> names = new ArrayList<>();
            object.propertyNames().forEach(names::add);
            for (String name : names) {
                if (isSensitiveKey(name)) {
                    object.put(name, MASK);
                }
                else {
                    object.set(name, maskNodeInPlace(object.get(name)));
                }
            }
        }
        else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                array.set(i, maskNodeInPlace(array.get(i)));
            }
        }
        return node;
    }

/**
 * Masks sensitive patterns in free text: URL identifiers, tokens
 * {@code Bearer}/{@code Basic}, key/value pairs (including JSON such as
 * {@code "password":"..."}), naked JWTs ({@code eyJ...eyJ...sig}) and well-known API key
 * formats ({@code sk-}, {@code ghp_}, {@code gho_}, {@code AKIA...}, {@code xoxb-}...).
 *
 * @param text text to mask, possibly {@code null}
 * @return the masked text (the same string if null or empty)
 */
    public static String maskText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = URL_CREDENTIALS.matcher(text).replaceAll("$1" + Matcher.quoteReplacement(MASK) + "@");
        // Key/value pairs first (they recognise "Authorization: Bearer ..." as a single value).
        Matcher matcher = KEY_VALUE.matcher(result);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String quote = matcher.group(1);
            // Keep the quoting style so that JSON stays valid: "password":"***MASKED***".
            String replacement = quote + matcher.group(2) + quote + matcher.group(3) + quote + MASK + quote;
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        result = AUTH_SCHEME.matcher(sb.toString()).replaceAll("$1 " + Matcher.quoteReplacement(MASK));
        // Tokens that carry no key name (log lines, error messages) are recognised by their own shape.
        result = JWT.matcher(result).replaceAll(Matcher.quoteReplacement(MASK));
        return API_KEY.matcher(result).replaceAll(Matcher.quoteReplacement(MASK));
    }
}
