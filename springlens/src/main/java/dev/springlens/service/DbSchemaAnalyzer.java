package dev.springlens.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure functions for {@code inspect_db_schema}: analysis of
 * {@code pg_indexes.indexdef} definitions and decision of whether an index supports a foreign key.
 *
 * <p>An index supports a foreign key when it is valid, non-partial, and its N leading key columns
 * exactly match the N foreign key columns (the order among these N columns is irrelevant).
 * Expression parts, {@code INCLUDE} columns and the {@code WHERE} predicate are not key columns.</p>
 */
public final class DbSchemaAnalyzer {

    private static final Pattern USING_KEY = Pattern.compile("(?i)\\bUSING\\s+\\w+\\s*\\(");
    private static final Pattern WHERE = Pattern.compile("(?i)\\bWHERE\\b");
    private static final Pattern INCLUDE = Pattern.compile("(?i)\\bINCLUDE\\s*\\(");
    private static final List<String> ORDER_MODIFIERS = List.of("ASC", "DESC", "NULLS FIRST", "NULLS LAST");

    private DbSchemaAnalyzer() {
    }

/**
 * PostgreSQL index and its attributes from {@code pg_indexes}/{@code pg_index}.
 *
 * @param name index name
 * @param definition {@code pg_indexes.indexdef} definition
 * @param unique {@code true} if the index is unique
 * @param valid {@code true} if the index is valid ({@code indisvalid})
 */
    public record IndexInfo(String name, String definition, boolean unique, boolean valid) {
    }

/**
 * Result of an index definition analysis.
 *
 * @param keyColumns key columns in order, stopping at the first expression
 * @param hasExpression {@code true} if a part is an expression (or not a simple column)
 * @param partial {@code true} if the index has a {@code WHERE} predicate
 * @param hasInclude {@code true} if the index has {@code INCLUDE} columns
 */
    public record IndexParse(List<String> keyColumns, boolean hasExpression, boolean partial, boolean hasInclude) {
    }

/**
 * Analyzes the list of key columns from an index definition
 * {@code CREATE [UNIQUE] INDEX ... USING method (...) [INCLUDE (...)] [WHERE ...]}.
 *
 * @param definition index definition, possibly {@code null}
 * @return the key columns and index attributes (never {@code null})
 */
    public static IndexParse parseIndexDefinition(String definition) {
        if (definition == null || definition.isBlank()) {
            return new IndexParse(List.of(), false, false, false);
        }
        Matcher using = USING_KEY.matcher(definition);
        if (!using.find()) {
            return new IndexParse(List.of(), true, false, false);
        }
        int keyStart = using.end(); // juste après '('
        int keyEnd = findMatchingParen(definition, keyStart - 1);
        if (keyEnd < 0) {
            return new IndexParse(List.of(), true, false, false);
        }
        String keyContent = definition.substring(keyStart, keyEnd);
        String remainder = definition.substring(keyEnd + 1);
        boolean partial = WHERE.matcher(remainder).find();
        boolean hasInclude = INCLUDE.matcher(remainder).find();

        List<String> keyColumns = new ArrayList<>();
        boolean hasExpression = false;
        for (String rawPart : splitTopLevel(keyContent)) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                continue;
            }
            String column = parseSimpleColumn(part);
            if (column == null) {
                // Une expression interrompt le préfixe de colonnes clés : les colonnes suivantes ne
                // peuvent pas être des colonnes clés de tête.
                hasExpression = true;
                break;
            }
            keyColumns.add(column);
        }
        return new IndexParse(List.copyOf(keyColumns), hasExpression, partial, hasInclude);
    }

/**
 * Indicates whether at least one valid and non-partial index starts exactly with the columns of
 * the foreign key (the N leading key columns are the N FK columns, in any order).
 *
 * @param fkColumns foreign key source columns, in the constraint order
 * @param indexes table indexes
 * @return {@code true} if an index supports the foreign key
 */
    public static boolean supportsForeignKey(List<String> fkColumns, List<IndexInfo> indexes) {
        if (fkColumns == null || fkColumns.isEmpty() || indexes == null || indexes.isEmpty()) {
            return false;
        }
        int n = fkColumns.size();
        Set<String> fkSet = new HashSet<>(fkColumns);
        if (fkSet.size() != n) {
            return false;
        }
        for (IndexInfo index : indexes) {
            if (index == null || !index.valid()) {
                continue;
            }
            IndexParse parsed = parseIndexDefinition(index.definition());
            if (parsed.partial() || parsed.keyColumns().size() < n) {
                continue;
            }
            Set<String> leading = new HashSet<>(parsed.keyColumns().subList(0, n));
            if (leading.size() == n && leading.equals(fkSet)) {
                return true;
            }
        }
        return false;
    }

    private static int findMatchingParen(String text, int openIndex) {
        int depth = 0;
        boolean inQuote = false;
        for (int i = openIndex; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuote) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        i++; // guillemet échappé dans un identifiant quoté
                    }
                    else {
                        inQuote = false;
                    }
                }
                continue;
            }
            if (ch == '"') {
                inQuote = true;
            }
            else if (ch == '(') {
                depth++;
            }
            else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static List<String> splitTopLevel(String text) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean inQuote = false;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuote) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        i++;
                    }
                    else {
                        inQuote = false;
                    }
                }
                continue;
            }
            if (ch == '"') {
                inQuote = true;
            }
            else if (ch == '(') {
                depth++;
            }
            else if (ch == ')') {
                depth--;
            }
            else if (ch == ',' && depth == 0) {
                parts.add(text.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(text.substring(start));
        return parts;
    }

    /**
     * Retourne le nom de colonne lorsque la partie clé est une référence de colonne simple avec
     * les modificateurs optionnels {@code ASC}/{@code DESC}, {@code NULLS FIRST/LAST} et
     * {@code COLLATE} ; retourne {@code null} pour une expression, une classe d'opérateur ou tout
     * autre élément qui n'est pas une colonne simple.
     *
     * @param part partie clé brute (entre virgules de premier niveau)
     * @return le nom de colonne normalisé, ou {@code null}
     */
    static String parseSimpleColumn(String part) {
        String text = part.trim();
        if (text.isEmpty() || text.startsWith("(")) {
            return null;
        }
        String column;
        String rest;
        if (text.startsWith("\"")) {
            StringBuilder name = new StringBuilder();
            int i = 1;
            boolean closed = false;
            while (i < text.length()) {
                char ch = text.charAt(i);
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        name.append('"');
                        i += 2;
                    }
                    else {
                        i++;
                        closed = true;
                        break;
                    }
                }
                else {
                    name.append(ch);
                    i++;
                }
            }
            if (!closed) {
                return null;
            }
            column = name.toString();
            rest = text.substring(i).trim();
        }
        else {
            int i = 0;
            while (i < text.length()) {
                char ch = text.charAt(i);
                if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '$') {
                    i++;
                }
                else {
                    break;
                }
            }
            if (i == 0) {
                return null;
            }
            column = text.substring(0, i).toLowerCase(Locale.ROOT);
            rest = text.substring(i).trim();
        }
        if (rest.contains("(")) {
            return null;
        }
        // Retire les modificateurs autorisés qui ne changent pas l'ordre. Tout autre jeton restant
        // (par exemple une classe d'opérateur comme varchar_pattern_ops) signifie que l'index peut
        // ne pas couvrir les recherches d'égalité d'une FK.
        rest = stripModifiers(rest);
        if (!rest.isEmpty()) {
            return null;
        }
        return column;
    }

    private static String stripModifiers(String rest) {
        String value = rest.trim();
        boolean changed = true;
        while (changed && !value.isEmpty()) {
            changed = false;
            String upper = value.toUpperCase(Locale.ROOT);
            if (upper.startsWith("COLLATE ")) {
                value = value.substring("COLLATE ".length()).trim();
                if (value.startsWith("\"")) {
                    int i = 1;
                    while (i < value.length()) {
                        if (value.charAt(i) == '"') {
                            if (i + 1 < value.length() && value.charAt(i + 1) == '"') {
                                i += 2;
                            }
                            else {
                                i++;
                                break;
                            }
                        }
                        else {
                            i++;
                        }
                    }
                    value = value.substring(Math.min(i, value.length())).trim();
                }
                else {
                    int i = 0;
                    while (i < value.length() && !Character.isWhitespace(value.charAt(i))) {
                        i++;
                    }
                    value = value.substring(i).trim();
                }
                changed = true;
                continue;
            }
            for (String modifier : ORDER_MODIFIERS) {
                if (upper.equals(modifier) || upper.startsWith(modifier + " ")) {
                    value = value.substring(modifier.length()).trim();
                    changed = true;
                    break;
                }
            }
        }
        return value;
    }
}
