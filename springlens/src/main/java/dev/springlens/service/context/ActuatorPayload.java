package dev.springlens.service.context;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Utilitaires de lecture défensive des réponses JSON d'Actuator.
 *
 * <p>Les payloads Actuator varient selon la version de Spring Boot et la configuration de
 * l'application cible : un champ attendu peut être absent, {@code null}, un objet, un tableau ou
 * un scalaire. Ces méthodes normalisent ces cas sans jamais lever d'exception : un nœud absent ou
 * du mauvais type est traité comme vide. Elles ne modifient jamais les nœuds reçus.</p>
 */
public final class ActuatorPayload {

    private ActuatorPayload() {
    }

    /**
     * Retourne les propriétés d'un nœud objet, ou une collection vide si le nœud est absent ou
     * n'est pas un objet.
     *
     * @param node nœud JSON éventuellement {@code null}
     * @return les entrées clé/valeur du nœud, jamais {@code null}
     */
    public static Collection<Map.Entry<String, JsonNode>> objectEntries(JsonNode node) {
        if (node == null || !node.isObject()) {
            return List.of();
        }
        return node.properties();
    }

    /**
     * Retourne les éléments d'un nœud tableau, ou une liste vide si le nœud est absent ou n'est
     * pas un tableau.
     *
     * @param node nœud JSON éventuellement {@code null}
     * @return les éléments du tableau, jamais {@code null}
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
     * Normalise une valeur « une ou plusieurs entrées » : un tableau est renvoyé tel quel, un
     * objet ou un scalaire est enveloppé dans une liste à un élément, et une valeur absente ou
     * {@code null} donne une liste vide.
     *
     * @param node nœud JSON éventuellement {@code null}
     * @return les entrées normalisées, jamais {@code null}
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
     * Convertit un nœud en liste de chaînes. Un tableau est converti élément par élément (les
     * éléments {@code null} sont ignorés) ; un scalaire donne une liste à un élément ; une valeur
     * absente ou non scalaire donne une liste vide.
     *
     * @param node nœud JSON éventuellement {@code null}
     * @return les chaînes extraites, jamais {@code null}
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
     * Convertit un nœud en texte : une chaîne est renvoyée telle quelle, un nombre ou un booléen
     * via {@link JsonNode#asString()}, un objet ou un tableau via sa représentation JSON. Un nœud
     * absent, {@code null} ou manquant donne {@code null}.
     *
     * @param node nœud JSON éventuellement {@code null}
     * @return le texte du nœud, ou {@code null}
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
     * Teste si au moins une des valeurs contient le filtre, sans tenir compte de la casse.
     * Un filtre {@code null} correspond à tout (aucun filtrage).
     *
     * @param filter filtre déjà normalisé (ou {@code null})
     * @param values valeurs à tester, {@code null} autorisées
     * @return {@code true} si le filtre est {@code null} ou correspond à une valeur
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
     * Ajoute le champ {@code filter} au résultat uniquement lorsque le filtre est présent, afin
     * de ne pas exposer un champ {@code null} ou vide dans le JSON.
     *
     * @param node nœud résultat
     * @param filter filtre normalisé, éventuellement {@code null}
     */
    public static void putFilter(ObjectNode node, String filter) {
        if (filter != null) {
            node.put("filter", filter);
        }
    }

}
