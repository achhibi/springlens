package dev.springlens.security;

import java.util.ArrayList;
import java.util.List;

import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.LexerRules;

/**
 * Dialect-aware SQL lexer, shared by the read-only validator and the SQL normalizer.
 *
 * <p>It ignores whitespace and comments and recognizes string literals, quoted identifiers and numeric
 * literals following the {@link LexerRules} of the target database:</p>
 * <ul>
 *   <li>PostgreSQL: {@code --} comments, nested {@code /* ... *&#47;} comments, {@code '...'} and
 *       {@code E'...'} strings, {@code $$...$$} / {@code $tag$...$tag$} strings, {@code "..."} identifiers;</li>
 *   <li>MySQL / MariaDB: {@code #} comments, {@code --} comments only when followed by whitespace,
 *       non-nested block comments, backslash escapes in {@code '...'} and {@code "..."} strings,
 *       {@code `...`} identifiers; executable comments ({@code /*! ... *&#47;}, {@code /*M! ... *&#47;}) are
 *       reported as {@link TokenType#UNSAFE};</li>
 *   <li>Oracle: {@code --} comments, non-nested block comments, {@code '...'} strings, alternative quoting
 *       {@code q'[...]'} (and {@code nq'...'}), {@code "..."} identifiers.</li>
 * </ul>
 *
 * <p>This is not a full SQL parser: it only guarantees that keywords located in strings, quoted identifiers or
 * comments are not confused with SQL tokens. Its security value lies in never being <em>desynchronized</em> from
 * the server: every construct the server could read differently (an executable comment, a literal whose end
 * depends on a backslash setting, an unterminated literal or comment) is reported as {@link TokenType#UNSAFE} by
 * the strict, dialect-aware overloads, so that the validator can fail closed.</p>
 */
public final class SqlLexer {

    /**
     * Nature of an SQL token.
     */
    public enum TokenType {
        /** Unquoted word: keyword or identifier. */
        WORD,
        /** Quoted identifier ({@code "..."} or {@code `...`}, quotes included in the text). */
        QUOTED_IDENT,
        /** String literal, escaped, dollar-delimited or alternatively quoted (delimiters included). */
        STRING,
        /** Numeric literal (possibly decimal or exponential). */
        NUMBER,
        /** Single-character punctuation or operator. */
        SYMBOL,
        /**
         * Construct the server might read differently from this lexer (executable comment, literal whose end
         * depends on a server setting, unterminated literal, identifier or comment). Only produced by the strict
         * overloads; tokenization stops right after it and the text holds the offending input from its start.
         */
        UNSAFE
    }

    /**
     * SQL token extracted from a query.
     *
     * @param type token type
     * @param text raw token text (delimiters included for strings and quoted identifiers)
     * @param start start index in the original string (inclusive)
     * @param end end index in the original string (exclusive)
     */
    public record Token(TokenType type, String text, int start, int end) {
    }

    private SqlLexer() {
    }

    /**
     * Tokenizes a SQL query with the PostgreSQL rules, in lenient mode (backward-compatible behaviour used by the
     * SQL normalizer): unterminated constructs extend to the end of the input and {@link TokenType#UNSAFE} is never
     * produced. Whitespace and comments do not produce tokens.
     *
     * @param sql SQL query, possibly {@code null}
     * @return list of tokens (empty if {@code sql} is null or empty), never {@code null}
     */
    public static List<Token> tokenize(String sql) {
        return new Scanner(sql, LexerRules.POSTGRESQL, false).run();
    }

    /**
     * Tokenizes a SQL query with the given lexical rules, in strict mode: any construct that could desynchronize
     * this lexer from the server produces a final {@link TokenType#UNSAFE} token.
     *
     * @param sql SQL query, possibly {@code null}
     * @param rules lexical rules of the target database; {@code null} means PostgreSQL
     * @return list of tokens (empty if {@code sql} is null or empty), never {@code null}
     */
    public static List<Token> tokenize(String sql, LexerRules rules) {
        return new Scanner(sql, rules == null ? LexerRules.POSTGRESQL : rules, true).run();
    }

    /**
     * Tokenizes a SQL query with the lexical rules of a dialect, in strict mode (see
     * {@link #tokenize(String, LexerRules)}).
     *
     * @param sql SQL query, possibly {@code null}
     * @param dialect target database dialect; {@code null} means PostgreSQL
     * @return list of tokens (empty if {@code sql} is null or empty), never {@code null}
     */
    public static List<Token> tokenize(String sql, DatabaseDialect dialect) {
        return tokenize(sql, dialect == null ? null : dialect.lexerRules());
    }

    /** Single-use scanner holding the position, so that the rule branches stay small. */
    private static final class Scanner {

        private final String sql;
        private final int n;
        private final LexerRules rules;
        private final boolean strict;
        private final List<Token> tokens = new ArrayList<>();
        private int i;

        Scanner(String sql, LexerRules rules, boolean strict) {
            this.sql = sql == null ? "" : sql;
            this.n = this.sql.length();
            this.rules = rules;
            this.strict = strict;
        }

        List<Token> run() {
            while (i < n) {
                char c = sql.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                }
                else if (c == '-' && at(i + 1) == '-' && dashStartsComment()) {
                    skipLine();
                }
                else if (c == '#' && rules.hashLineComments()) {
                    skipLine();
                }
                else if (c == '/' && at(i + 1) == '*') {
                    blockComment();
                }
                else if (rules.alternativeQuoting() && startsAlternativeQuote(c)) {
                    alternativeQuote();
                }
                else if (rules.escapeStringPrefix() && (c == 'E' || c == 'e') && at(i + 1) == '\''
                        && !precededByWordPart()) {
                    escapeString();
                }
                else if (c == '\'') {
                    quoted('\'', TokenType.STRING, rules.backslashEscapesInStrings(), rules.configurableBackslashEscapes());
                }
                else if (c == '"') {
                    if (rules.doubleQuotesAreStrings()) {
                        quoted('"', TokenType.STRING, rules.backslashEscapesInStrings(),
                                rules.configurableBackslashEscapes());
                    }
                    else {
                        quoted('"', TokenType.QUOTED_IDENT, false, false);
                    }
                }
                else if (c == '`' && rules.backtickQuotedIdentifiers()) {
                    quoted('`', TokenType.QUOTED_IDENT, false, false);
                }
                else if (c == '$' && rules.dollarQuotedStrings()) {
                    dollar();
                }
                else if (Character.isDigit(c) || (c == '.' && Character.isDigit(at(i + 1)))) {
                    number();
                }
                else if (Character.isLetter(c) || c == '_') {
                    int start = i;
                    i++;
                    while (i < n && isWordPart(sql.charAt(i))) {
                        i++;
                    }
                    add(TokenType.WORD, start, i);
                }
                else {
                    // Any other character is a symbol (punctuation, operator, '?' placeholder...).
                    add(TokenType.SYMBOL, i, i + 1);
                    i++;
                }
            }
            return tokens;
        }

        private char at(int index) {
            return index >= 0 && index < n ? sql.charAt(index) : '\0';
        }

        private boolean precededByWordPart() {
            return i > 0 && isWordPart(sql.charAt(i - 1));
        }

        private void add(TokenType type, int start, int end) {
            tokens.add(new Token(type, sql.substring(start, end), start, end));
        }

        /**
         * Reports an unsafe construct in strict mode and stops the scan (the rest of the input can no longer be
         * interpreted reliably).
         *
         * @return {@code true} if the construct was reported (strict mode)
         */
        private boolean unsafe(int start) {
            if (!strict) {
                return false;
            }
            add(TokenType.UNSAFE, start, n);
            i = n;
            return true;
        }

        private boolean dashStartsComment() {
            if (!rules.dashCommentRequiresWhitespace()) {
                return true;
            }
            // MySQL: "--" must be followed by whitespace or a control character; "1--1" is arithmetic, and
            // treating it as a comment would hide the rest of the line from the validator.
            char next = at(i + 2);
            return i + 2 >= n || Character.isWhitespace(next) || next < 0x20;
        }

        private void skipLine() {
            while (i < n && sql.charAt(i) != '\n') {
                i++;
            }
        }

        private void blockComment() {
            int start = i;
            if (rules.executableComments()
                    && (at(i + 2) == '!' || ((at(i + 2) == 'M' || at(i + 2) == 'm') && at(i + 3) == '!'))) {
                // MySQL/MariaDB execute the content of /*! ... */ and /*M! ... */: never treat it as a comment.
                if (unsafe(start)) {
                    return;
                }
            }
            i += 2;
            int depth = 1;
            while (i < n && depth > 0) {
                if (rules.nestedBlockComments() && sql.charAt(i) == '/' && at(i + 1) == '*') {
                    depth++;
                    i += 2;
                }
                else if (sql.charAt(i) == '*' && at(i + 1) == '/') {
                    depth--;
                    i += 2;
                }
                else {
                    i++;
                }
            }
            if (depth > 0) {
                unsafe(start);
            }
        }

        private boolean startsAlternativeQuote(char c) {
            if (precededByWordPart()) {
                return false;
            }
            if ((c == 'q' || c == 'Q') && at(i + 1) == '\'') {
                return true;
            }
            return (c == 'n' || c == 'N') && (at(i + 1) == 'q' || at(i + 1) == 'Q') && at(i + 2) == '\'';
        }

        private void alternativeQuote() {
            int start = i;
            int quote = (sql.charAt(i) == 'q' || sql.charAt(i) == 'Q') ? i + 1 : i + 2;
            int delimiterIndex = quote + 1;
            char open = at(delimiterIndex);
            if (delimiterIndex >= n || Character.isWhitespace(open) || open == '\'') {
                // Oracle refuses these delimiters; do not guess where the literal ends.
                if (!unsafe(start)) {
                    add(TokenType.STRING, start, n);
                    i = n;
                }
                return;
            }
            char close = switch (open) {
                case '[' -> ']';
                case '{' -> '}';
                case '(' -> ')';
                case '<' -> '>';
                default -> open;
            };
            for (int j = delimiterIndex + 1; j + 1 < n; j++) {
                if (sql.charAt(j) == close && sql.charAt(j + 1) == '\'') {
                    add(TokenType.STRING, start, j + 2);
                    i = j + 2;
                    return;
                }
            }
            if (!unsafe(start)) {
                add(TokenType.STRING, start, n);
                i = n;
            }
        }

        private void escapeString() {
            int start = i;
            int end = scanQuoted(i + 1, '\'', true);
            if (end < 0) {
                if (unsafe(start)) {
                    return;
                }
                end = n;
            }
            add(TokenType.STRING, start, end);
            i = end;
        }

        private void quoted(char delimiter, TokenType type, boolean backslashEscapes, boolean checkAmbiguity) {
            int start = i;
            int plainEnd = scanQuoted(start, delimiter, false);
            int end = plainEnd;
            if (backslashEscapes || checkAmbiguity) {
                int escapedEnd = scanQuoted(start, delimiter, true);
                if (backslashEscapes) {
                    end = escapedEnd;
                }
                // The server decides with a setting (standard_conforming_strings, NO_BACKSLASH_ESCAPES) that the
                // validator cannot see: if both readings disagree on where the literal ends, refuse it.
                if (checkAmbiguity && plainEnd != escapedEnd && unsafe(start)) {
                    return;
                }
            }
            if (end < 0) {
                if (unsafe(start)) {
                    return;
                }
                end = n;
            }
            add(type, start, end);
            i = end;
        }

        /**
         * Finds the end of a quoted construct whose opening delimiter is at {@code quoteIndex}.
         *
         * @return the index just after the closing delimiter, or {@code -1} if unterminated
         */
        private int scanQuoted(int quoteIndex, char delimiter, boolean backslashEscapes) {
            int j = quoteIndex + 1;
            while (j < n) {
                char ch = sql.charAt(j);
                if (backslashEscapes && ch == '\\') {
                    j += 2;
                }
                else if (ch == delimiter) {
                    if (j + 1 < n && sql.charAt(j + 1) == delimiter) {
                        j += 2;
                    }
                    else {
                        return j + 1;
                    }
                }
                else {
                    j++;
                }
            }
            return -1;
        }

        private void dollar() {
            int delimiterEnd = findDollarTagEnd();
            if (delimiterEnd < 0) {
                add(TokenType.SYMBOL, i, i + 1);
                i++;
                return;
            }
            String delimiter = sql.substring(i, delimiterEnd);
            int close = sql.indexOf(delimiter, delimiterEnd);
            if (close < 0 && unsafe(i)) {
                return;
            }
            int end = close >= 0 ? close + delimiter.length() : n;
            add(TokenType.STRING, i, end);
            i = end;
        }

        private int findDollarTagEnd() {
            int j = i + 1;
            if (j < n && sql.charAt(j) == '$') {
                return j + 1;
            }
            if (j >= n || !(Character.isLetter(sql.charAt(j)) || sql.charAt(j) == '_')) {
                return -1;
            }
            j++;
            while (j < n && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) {
                j++;
            }
            if (j < n && sql.charAt(j) == '$') {
                return j + 1;
            }
            return -1;
        }

        private void number() {
            int start = i;
            if (sql.charAt(i) == '.') {
                i++;
                i = consumeDigits(i);
            }
            else {
                i = consumeDigits(i);
                if (i < n && sql.charAt(i) == '.' && at(i + 1) != '.') {
                    i++;
                    i = consumeDigits(i);
                }
            }
            if (i < n && (sql.charAt(i) == 'e' || sql.charAt(i) == 'E')) {
                int j = i + 1;
                if (j < n && (sql.charAt(j) == '+' || sql.charAt(j) == '-')) {
                    j++;
                }
                if (j < n && Character.isDigit(sql.charAt(j))) {
                    i = consumeDigits(j);
                }
            }
            add(TokenType.NUMBER, start, i);
        }

        private int consumeDigits(int index) {
            int j = index;
            while (j < n && (Character.isDigit(sql.charAt(j)) || sql.charAt(j) == '_')) {
                j++;
            }
            return j;
        }
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}
