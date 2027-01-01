package dev.springlens.json;

import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Shared defensive helpers for reading and writing Jackson 3 {@link JsonNode} values.
 *
 * <p>Payloads received from Actuator or PostgreSQL EXPLAIN may omit a field, carry a JSON
 * {@code null} or use an unexpected type. The readers below never throw: an absent, {@code null}
 * or mistyped node yields {@code null} (or the supplied default). The writers only add a field
 * when that is the documented behaviour, so that optional values never leak as {@code null}.
 * Input nodes are never mutated.</p>
 */
public final class JsonNodes {

    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");

    private JsonNodes() {
    }

    /**
     * Tells whether a node is {@code null}, a JSON {@code null} or a missing node.
     *
     * @param node node to test, possibly {@code null}
     * @return {@code true} if the node carries no value
     */
    public static boolean isAbsent(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    /**
     * Reads the textual form of a node, including numbers, booleans and containers.
     *
     * @param node node to read, possibly {@code null}
     * @return the string value or {@link JsonNode#asString()}, or {@code null} if absent
     */
    public static String textOrNull(JsonNode node) {
        if (isAbsent(node)) {
            return null;
        }
        return node.isString() ? node.stringValue() : node.asString();
    }

    /**
     * Reads the text of a scalar (value) node only.
     *
     * @param node node to read, possibly {@code null}
     * @return the scalar text, or {@code null} if absent or if the node is an object or array
     */
    public static String scalarText(JsonNode node) {
        if (isAbsent(node) || !node.isValueNode()) {
            return null;
        }
        return node.asString();
    }

    /**
     * Reads the text of a scalar node, treating blank text and containers as absent.
     *
     * @param node node to read, possibly {@code null}
     * @return the untrimmed text, or {@code null} if absent, blank or not a scalar
     */
    public static String nonBlankText(JsonNode node) {
        if (isAbsent(node) || node.isObject() || node.isArray()) {
            return null;
        }
        String value = node.asString();
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * Reads a numeric node as a {@code Double}.
     *
     * @param node node to read, possibly {@code null}
     * @return the numeric value, or {@code null} if the node is absent or not a number
     */
    public static Double numberOrNull(JsonNode node) {
        if (isAbsent(node) || !node.isNumber()) {
            return null;
        }
        return node.doubleValue();
    }

    /**
     * Reads a numeric node as a {@code Long}.
     *
     * @param node node to read, possibly {@code null}
     * @return the numeric value, or {@code null} if the node is absent or not a number
     */
    public static Long longOrNull(JsonNode node) {
        return node != null && node.isNumber() ? Long.valueOf(node.longValue()) : null;
    }

    /**
     * Reads a numeric node as a {@code long} with a default.
     *
     * @param node node to read, possibly {@code null}
     * @param defaultValue value returned if the node is absent or not a number
     * @return the numeric value or {@code defaultValue}
     */
    public static long longOrDefault(JsonNode node, long defaultValue) {
        return node != null && node.isNumber() ? node.longValue() : defaultValue;
    }

    /**
     * Removes ANSI escape sequences (colors, cursor moves) from a log line.
     *
     * @param line raw line, must not be {@code null}
     * @return the line without escape sequences
     */
    public static String stripAnsi(String line) {
        return ANSI.matcher(line).replaceAll("");
    }

    /**
     * Adds a text field only when the value is non-null.
     *
     * @param node target object
     * @param field field name
     * @param value value, possibly {@code null}
     */
    public static void putIfNotNull(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    /**
     * Adds a text field, writing a JSON {@code null} when the value is {@code null}.
     *
     * @param node target object
     * @param field field name
     * @param value value, possibly {@code null}
     */
    public static void putNullableText(ObjectNode node, String field, String value) {
        if (value == null) {
            node.putNull(field);
        }
        else {
            node.put(field, value);
        }
    }

    /**
     * Copies a numeric node into an object. Number nodes are immutable, so the node itself is
     * shared and no {@code deepCopy()} is needed.
     *
     * @param node target object
     * @param field field name
     * @param value candidate value; ignored unless it is a number
     */
    public static void putNumberIfPresent(ObjectNode node, String field, JsonNode value) {
        if (value != null && value.isNumber()) {
            node.set(field, value);
        }
    }
}
