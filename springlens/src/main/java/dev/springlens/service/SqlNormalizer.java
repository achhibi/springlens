package dev.springlens.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.springlens.security.SqlLexer;
import dev.springlens.security.SqlLexer.Token;
import dev.springlens.security.SqlLexer.TokenType;

/**
 * Normalise le SQL pour le regroupement (détection N+1) et l'affichage sûr.
 *
 * <ul>
 *   <li>Les commentaires sont supprimés par {@link SqlLexer}.</li>
 *   <li>Les littéraux chaîne, numériques, entre dollars et numériques signés deviennent {@code ?}.</li>
 *   <li>Les mots-clés et identifiants non quotés sont mis en minuscules ; les identifiants entre
 *       guillemets doubles sont préservés.</li>
 *   <li>Les espaces sont compactés, un point-virgule final est retiré et les placeholders
 *       {@code ?} existants sont conservés.</li>
 * </ul>
 *
 * <p>La forme normalisée ne contient jamais de valeur littérale et peut donc être renvoyée au
 * client MCP sans risque.</p>
 */
public final class SqlNormalizer {

    private static final Set<String> MULTI_CHAR_OPERATORS = Set.of(
            "::", "->", "->>", "#>", "#>>", "@>", "<@", "<>", "!=", "<=", ">=", "||", ":=", "~*", "!~", "!~*", "?|", "?&", "@@", "#-");

    /** Mots-clés après lesquels une parenthèse ouvrante est précédée d'un espace (cosmétique uniquement). */
    private static final Set<String> SPACE_BEFORE_PAREN = Set.of(
            "select", "from", "where", "and", "or", "not", "in", "values", "as", "on", "using", "exists",
            "union", "all", "any", "some", "case", "when", "then", "else", "returning", "over", "filter",
            "within", "group", "order", "by", "having", "limit", "offset", "join", "lateral", "with",
            "distinct", "is", "like", "ilike", "between", "similar", "to", "set", "into", "insert", "update",
            "delete", "table", "default", "check");

    private SqlNormalizer() {
    }

    /**
     * Normalise une requête SQL.
     *
     * @param sql requête brute, éventuellement {@code null}
     * @return la requête normalisée (chaîne vide si l'entrée est nulle ou blanche)
     */
    public static String normalize(String sql) {
        if (sql == null || sql.isBlank()) {
            return "";
        }
        List<Token> tokens = SqlLexer.tokenize(sql);
        List<OutputToken> output = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            TokenType type = token.type();
            if (type == TokenType.STRING || type == TokenType.NUMBER) {
                output.add(new OutputToken("?", false, true));
                continue;
            }
            if (type == TokenType.WORD) {
                output.add(new OutputToken(token.text().toLowerCase(Locale.ROOT), false, false));
                continue;
            }
            if (type == TokenType.QUOTED_IDENT) {
                output.add(new OutputToken(token.text(), false, false));
                continue;
            }
            // SYMBOL
            String text = token.text();
            if (text.equals(";")) {
                continue;
            }
            // Littéral numérique signé : -1, +2.5, -.5 -> un seul placeholder.
            if ((text.equals("-") || text.equals("+")) && i + 1 < tokens.size()
                    && tokens.get(i + 1).type() == TokenType.NUMBER
                    && tokens.get(i + 1).start() == token.end()) {
                output.add(new OutputToken("?", false, true));
                i++;
                continue;
            }
            // Regrouper les caractères d'opérateur adjacents (::, <>, >=, ->, ...).
            String combined = combineOperator(tokens, i);
            if (combined != null) {
                output.add(new OutputToken(combined, true, false));
                i += combined.length() - 1;
                continue;
            }
            output.add(new OutputToken(text, true, false));
        }
        return join(output);
    }

    private record OutputToken(String text, boolean symbol, boolean literalPlaceholder) {
    }

    private static String combineOperator(List<Token> tokens, int index) {
        Token first = tokens.get(index);
        if (!first.text().equals(":") && !first.text().equals("-") && !first.text().equals("#")
                && !first.text().equals("@") && !first.text().equals("<") && !first.text().equals(">")
                && !first.text().equals("!") && !first.text().equals("|") && !first.text().equals("?")
                && !first.text().equals("~")) {
            return null;
        }
        for (int length = 3; length >= 2; length--) {
            if (index + length > tokens.size()) {
                continue;
            }
            StringBuilder candidate = new StringBuilder();
            int expectedStart = first.start();
            boolean adjacent = true;
            for (int k = 0; k < length; k++) {
                Token t = tokens.get(index + k);
                if (t.type() != TokenType.SYMBOL || t.start() != expectedStart) {
                    adjacent = false;
                    break;
                }
                candidate.append(t.text());
                expectedStart = t.end();
            }
            if (adjacent && MULTI_CHAR_OPERATORS.contains(candidate.toString())) {
                return candidate.toString();
            }
        }
        return null;
    }

    private static String join(List<OutputToken> tokens) {
        StringBuilder sb = new StringBuilder();
        OutputToken previous = null;
        for (OutputToken current : tokens) {
            if (previous != null && needsSpace(previous, current)) {
                sb.append(' ');
            }
            sb.append(current.text());
            previous = current;
        }
        return sb.toString();
    }

    private static boolean needsSpace(OutputToken previous, OutputToken current) {
        String cur = current.text();
        String prev = previous.text();

        // Jamais d'espace avant une virgule, une parenthèse/crochet fermant, un point ou un cast.
        if (cur.equals(",") || cur.equals(")") || cur.equals("]") || cur.equals(".") || cur.equals("::")) {
            return false;
        }
        // Jamais d'espace après une parenthèse/crochet ouvrant, un point ou un cast.
        if (prev.equals("(") || prev.equals("[") || prev.equals(".") || prev.equals("::")) {
            return false;
        }
        // Appel de fonction ou modificateur de type : count(*), liste IN, etc.
        if (cur.equals("(") && !previous.symbol) {
            String prevLower = prev.toLowerCase(Locale.ROOT);
            if (previous.literalPlaceholder || SPACE_BEFORE_PAREN.contains(prevLower)) {
                return true;
            }
            return false;
        }
        // Une virgule est suivie d'un espace : "a, b".
        if (prev.equals(",")) {
            return true;
        }
        // Placeholder directement dans des parenthèses ou après un cast : "(?, ?)", "?::text".
        if (cur.equals("::")) {
            return false;
        }
        return true;
    }
}
