package dev.springlens.service.context;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Defensive reading utilities for Actuator JSON responses.
 *
 * <p>Actuator payloads vary by Spring Boot version and target application configuration:
 * an expected field may be absent, {@code null}, an object, an array, or a scalar.
 * These methods normalize such cases without ever throwing an exception: a missing or
 * wrongly-typed node is treated as empty. They never mutate the received nodes.</p>
 */
public final class ActuatorPayload {

    private ActuatorPayload() {
    }

    /**
     * Returns the properties of an object node, or an empty collection if the node is absent or
     * is not an object.
     *
     * @param node JSON node, possibly {@code null}
     * @return the key/value entries of the node, never {@code null}
     */
    public static Collection<Map.Entry<String, JsonNode>> objectEntries(JsonNode node) {
        if (node == null || !node.isObject()) {
            return List.of();
        }
        return node.properties();
    }

    /**
     * Returns the elements of an array node, or an empty list if the node is absent or
     * is not an array.
     *
     * @param node JSON node, possibly {@code null}
     * @return the array elements, never {@code null}
     */
    public static List<JsonNode> arrayElements(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<JsonNode> list = new ArrayList<>();
        node.forEach(list::add);
        return list;
    }

    /**
     * Normalizes a "one or more entries" value: an array is returned as-is, an
     * object or scalar is wrapped in a single-element list, and a missing or
     * {@code null} value yields an empty list.
     *
     * @param node JSON node, possibly {@code null}
     * @return the normalized entries, never {@code null}
     */
    public static List<JsonNode> asEntries(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return List.of();
        }
        if (node.isArray()) {
            List<JsonNode> list = new ArrayList<>();
            node.forEach(list::add);
            return list;
        }
        return List.of(node);
    }

    /**
     * Converts a node to a list of strings. An array is converted element by element
     * ({@code null} elements are ignored); a scalar yields a single-element list; a missing
     * or non-scalar value yields an empty list.
     *
     * @param node JSON node, possibly {@code null}
     * @return the extracted strings, never {@code null}
     */
    public static List<String> stringList(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return List.of();
        }
        if (node.isArray()) {
            List<String> values = new ArrayList<>();
            for (JsonNode element : node) {
                String value = scalar(element);
                if (value != null) {
                    values.add(value);
                }
            }
            return values;
        }
        String single = scalar(node);
        return single == null ? List.of() : List.of(single);
    }

    /**
     * Converts a node to text: a string is returned as-is, a number or boolean via
     * {@link JsonNode#asString()}, an object or array via its JSON representation.
     * A missing, {@code null}, or null node yields {@code null}.
     *
     * @param node JSON node, possibly {@code null}
     * @return the text of the node, or {@code null}
     */
    public static String scalar(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isString()) {
            return node.stringValue();
        }
        if (node.isNumber() || node.isBoolean()) {
            return node.asString();
        }
        return node.toString();
    }

    /**
     * Tests whether at least one of the values contains the filter, case-insensitively.
     * A {@code null} filter matches everything (no filtering).
     *
     * @param filter already normalized filter (or {@code null})
     * @param values values to test, {@code null} allowed
     * @return {@code true} if the filter is {@code null} or matches a value
     */
    public static boolean matches(String filter, String... values) {
        if (filter == null) {
            return true;
        }
        String needle = filter.toLowerCase(Locale.ROOT);
        for (String value : values) {
            if (value != null && value.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Adds the {@code filter} field to the result only when the filter is present, to
     * avoid exposing a {@code null} or empty field in the JSON.
     *
     * @param node result node
     * @param filter normalized filter, possibly {@code null}
     */
    public static void putFilter(ObjectNode node, String filter) {
        if (filter != null) {
            node.put("filter", filter);
        }
    }

}
