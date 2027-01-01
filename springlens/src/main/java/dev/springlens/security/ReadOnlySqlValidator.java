package dev.springlens.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.security.SqlLexer.Token;
import dev.springlens.security.SqlLexer.TokenType;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.PostgresDialect;

/**
 * Strict whitelist validator for SQL sent to {@code explain_sql_query}.
 *
 * <p>Accepted grammar: a single {@code SELECT ...} or {@code WITH ... SELECT ...}
 * instruction (with at most an optional trailing semicolon). Any destructive, write, DDL,
 * or administration keyword is refused, as is {@code SELECT INTO}, row locking clauses
 * ({@code FOR UPDATE}, {@code FOR SHARE}...), sequence mutation ({@code NEXT VALUE FOR}) and the side-effect
 * functions of the target dialect ({@link DatabaseDialect#isDangerousFunction(String)}), including their qualified
 * form ({@code pg_catalog.pg_sleep(...)}, {@code dbms_lock.sleep(...)}). Keywords are recognized only outside
 * literals, quoted identifiers and comments thanks to {@link SqlLexer}, used in strict mode with the lexical rules
 * of the dialect: constructs the server could read differently (MySQL executable comments, literals whose end
 * depends on a backslash setting, unterminated literals or comments) are refused.</p>
 *
 * <p>This validation is defense-in-depth: execution occurs in a read-only transaction
 * with systematic {@code rollback()} (see {@code ReadOnlyJdbcExecutor}).</p>
 */
public final class ReadOnlySqlValidator {

    /** Maximum accepted length of a SQL query. */
    public static final int MAX_SQL_LENGTH = 100_000;

    private static final String SELECT_HINT = "Only one read-only SELECT or WITH ... SELECT query is accepted.";

    private static final DatabaseDialect DEFAULT_DIALECT = new PostgresDialect();

    /** Destructive keywords, complemented by write / DDL / transaction / administration commands. */
    private static final Set<String> FORBIDDEN_KEYWORDS = Set.of(
            // Explicitly required by the SpringLens specification
            "insert", "update", "delete", "drop", "alter", "truncate", "grant", "call",
            // Additional defense in depth
            "revoke", "create", "merge", "copy", "vacuum", "reindex", "cluster", "refresh",
            "do", "lock", "begin", "commit", "rollback", "savepoint", "release", "prepare",
            "execute", "deallocate", "discard", "listen", "notify", "unlisten", "checkpoint",
            "import", "into",
            // MySQL / MariaDB / Oracle statements and file export clauses
            "outfile", "dumpfile", "handler", "replace", "kill", "flush", "shutdown", "rename", "load");

    /**
     * Forbidden keywords that are also the name of a harmless built-in function ({@code REPLACE(str, a, b)}):
     * they are accepted only when immediately followed by {@code (}.
     */
    private static final Set<String> KEYWORDS_ALLOWED_AS_FUNCTIONS = Set.of("replace");

    private static final Set<String> LOCKING_KEYWORDS = Set.of("update", "share", "no", "key");

    private ReadOnlySqlValidator() {
    }

    /**
     * Validates the query with the PostgreSQL rules and returns the executable SQL stripped of the optional
     * trailing semicolon (and anything following it). The query text is otherwise preserved as-is.
     *
     * @param sql SQL query provided by the MCP client
     * @return the cleaned query, ready to be prefixed with {@code EXPLAIN}
     * @throws SpringLensException codes {@link ErrorCodes#EMPTY_SQL}, {@link ErrorCodes#INVALID_SQL},
     *         {@link ErrorCodes#SQL_TOO_LONG}, {@link ErrorCodes#MULTI_STATEMENT_NOT_ALLOWED},
     *         {@link ErrorCodes#ONLY_SELECT_ALLOWED}, {@link ErrorCodes#FORBIDDEN_SQL_KEYWORD},
     *         {@link ErrorCodes#FORBIDDEN_LOCKING_CLAUSE} or
     *         {@link ErrorCodes#FORBIDDEN_SQL_FUNCTION} if the query is not a single read-only SELECT
     */
    public static String validateAndClean(String sql) {
        return validateAndClean(sql, DEFAULT_DIALECT);
    }

    /**
     * Validates the query with the lexical rules and side-effect functions of a dialect and returns the executable
     * SQL stripped of the optional trailing semicolon (and anything following it).
     *
     * @param sql SQL query provided by the MCP client
     * @param dialect target database dialect; {@code null} means PostgreSQL
     * @return the cleaned query, ready to be explained
     * @throws SpringLensException codes {@link ErrorCodes#EMPTY_SQL}, {@link ErrorCodes#INVALID_SQL} (including
     *         executable comments and ambiguous or unterminated literals), {@link ErrorCodes#SQL_TOO_LONG},
     *         {@link ErrorCodes#MULTI_STATEMENT_NOT_ALLOWED}, {@link ErrorCodes#ONLY_SELECT_ALLOWED},
     *         {@link ErrorCodes#FORBIDDEN_SQL_KEYWORD}, {@link ErrorCodes#FORBIDDEN_LOCKING_CLAUSE} or
     *         {@link ErrorCodes#FORBIDDEN_SQL_FUNCTION} if the query is not a single read-only SELECT
     */
    public static String validateAndClean(String sql, DatabaseDialect dialect) {
        DatabaseDialect target = dialect == null ? DEFAULT_DIALECT : dialect;
        if (sql == null || sql.isBlank()) {
            throw new SpringLensException(ErrorCodes.EMPTY_SQL, "SQL query is empty.", SELECT_HINT);
        }
        if (sql.indexOf('\0') >= 0) {
            throw new SpringLensException(ErrorCodes.INVALID_SQL, "SQL query contains a NUL character.", SELECT_HINT);
        }
        String trimmed = sql.trim();
        if (trimmed.length() > MAX_SQL_LENGTH) {
            throw new SpringLensException(ErrorCodes.SQL_TOO_LONG,
                    "SQL query exceeds " + MAX_SQL_LENGTH + " characters.", SELECT_HINT);
        }

        List<Token> tokens = SqlLexer.tokenize(trimmed, target.lexerRules());
        // Checked first: after an unsafe construct the token stream no longer reflects what the server parses,
        // so no other rule can be trusted.
        for (Token token : tokens) {
            if (token.type() == TokenType.UNSAFE) {
                throw unsafe(token);
            }
        }
        if (tokens.isEmpty()) {
            throw new SpringLensException(ErrorCodes.EMPTY_SQL, "SQL query contains no statement.", SELECT_HINT);
        }

        Token lastToken = tokens.get(tokens.size() - 1);
        List<Token> effective;
        String cleaned;
        if (lastToken.type() == TokenType.SYMBOL && lastToken.text().equals(";")) {
            effective = tokens.subList(0, tokens.size() - 1);
            cleaned = trimmed.substring(0, lastToken.start()).trim();
        }
        else {
            effective = tokens;
            cleaned = trimmed;
        }

        // Any remaining semicolon signals several statements or an embedded terminator.
        for (Token token : effective) {
            if (token.type() == TokenType.SYMBOL && token.text().equals(";")) {
                throw new SpringLensException(ErrorCodes.MULTI_STATEMENT_NOT_ALLOWED,
                        "Multiple SQL statements are not allowed.", SELECT_HINT);
            }
        }
        if (effective.isEmpty()) {
            throw new SpringLensException(ErrorCodes.EMPTY_SQL, "SQL query is empty.", SELECT_HINT);
        }

        Token first = effective.get(0);
        if (first.type() != TokenType.WORD) {
            throw new SpringLensException(ErrorCodes.ONLY_SELECT_ALLOWED,
                    "Only SELECT or WITH ... SELECT queries are allowed.", SELECT_HINT);
        }
        String firstWord = lower(first.text());
        boolean startsWithWith = firstWord.equals("with");
        if (!firstWord.equals("select") && !startsWithWith) {
            throw new SpringLensException(ErrorCodes.ONLY_SELECT_ALLOWED,
                    "Only SELECT or WITH ... SELECT queries are allowed (found '" + first.text() + "').", SELECT_HINT);
        }

        int depth = 0;
        boolean topLevelSelect = false;
        for (int i = 0; i < effective.size(); i++) {
            Token token = effective.get(i);
            if (token.type() == TokenType.SYMBOL) {
                if (token.text().equals("(")) {
                    depth++;
                }
                else if (token.text().equals(")")) {
                    depth--;
                    if (depth < 0) {
                        throw new SpringLensException(ErrorCodes.INVALID_SQL, "SQL query has unbalanced parentheses.", SELECT_HINT);
                    }
                }
                continue;
            }
            if (token.type() == TokenType.WORD) {
                String word = lower(token.text());
                if (FORBIDDEN_KEYWORDS.contains(word)
                        && !(KEYWORDS_ALLOWED_AS_FUNCTIONS.contains(word) && isFollowedBy(effective, i, "("))) {
                    throw new SpringLensException(ErrorCodes.FORBIDDEN_SQL_KEYWORD,
                            "SQL keyword '" + token.text().toUpperCase(Locale.ROOT) + "' is not allowed in read-only mode.",
                            SELECT_HINT);
                }
                if (word.equals("select") && depth == 0) {
                    topLevelSelect = true;
                }
                if (word.equals("for") && i + 1 < effective.size()) {
                    Token next = effective.get(i + 1);
                    if (next.type() == TokenType.WORD && LOCKING_KEYWORDS.contains(lower(next.text()))) {
                        throw new SpringLensException(ErrorCodes.FORBIDDEN_LOCKING_CLAUSE,
                                "Row-locking clauses (FOR UPDATE / FOR SHARE) are not allowed in read-only mode.", SELECT_HINT);
                    }
                }
                if (word.equals("next") && isWord(effective, i + 1, "value") && isWord(effective, i + 2, "for")) {
                    throw new SpringLensException(ErrorCodes.FORBIDDEN_SQL_FUNCTION,
                            "NEXT VALUE FOR mutates a sequence and is not allowed in read-only queries.", SELECT_HINT);
                }
            }
            if (isIdentifier(token, target)) {
                checkNameReference(effective, i, target);
            }
        }

        if (depth != 0) {
            throw new SpringLensException(ErrorCodes.INVALID_SQL, "SQL query has unbalanced parentheses.", SELECT_HINT);
        }
        if (startsWithWith && !topLevelSelect) {
            throw new SpringLensException(ErrorCodes.ONLY_SELECT_ALLOWED,
                    "A WITH query must end with a top-level SELECT.", SELECT_HINT);
        }
        return cleaned;
    }

    /**
     * Checks the (possibly qualified) name ending at {@code index}: a call ({@code name(}) is refused if the
     * dialect marks the function as dangerous; a qualified reference without parentheses is refused if the dialect
     * evaluates it with side effects (Oracle). Only the last segment of a dotted chain is examined, with the whole
     * chain as the qualified name.
     */
    private static void checkNameReference(List<Token> tokens, int index, DatabaseDialect dialect) {
        if (isFollowedBy(tokens, index, ".")) {
            return;
        }
        List<String> segments = new ArrayList<>();
        segments.add(0, unquoteIdentifier(tokens.get(index).text()));
        int k = index - 1;
        while (k - 1 >= 0 && isSymbol(tokens.get(k), ".") && isIdentifier(tokens.get(k - 1), dialect)) {
            segments.add(0, unquoteIdentifier(tokens.get(k - 1).text()));
            k -= 2;
        }
        String qualified = qualifiedName(segments);
        String displayed = String.join(".", segments);
        if (isFollowedBy(tokens, index, "(")) {
            if (dialect.isDangerousFunction(qualified)) {
                throw new SpringLensException(ErrorCodes.FORBIDDEN_SQL_FUNCTION,
                        "Function '" + displayed + "' is not allowed in read-only queries.", SELECT_HINT);
            }
        }
        else if (segments.size() > 1 && dialect.isDangerousReference(qualified)) {
            throw new SpringLensException(ErrorCodes.FORBIDDEN_SQL_FUNCTION,
                    "Reference '" + displayed + "' has side effects and is not allowed in read-only queries.", SELECT_HINT);
        }
    }

    /**
     * Rebuilds a qualified name where each segment is double-quoted, so that dots inside a quoted identifier are
     * not mistaken for separators by the dialect.
     */
    private static String qualifiedName(List<String> segments) {
        StringBuilder sb = new StringBuilder();
        for (String segment : segments) {
            if (!sb.isEmpty()) {
                sb.append('.');
            }
            sb.append('"').append(segment.replace("\"", "")).append('"');
        }
        return sb.toString();
    }

    /**
     * A name token: an unquoted word, a quoted identifier, or (MySQL without {@code ANSI_QUOTES}) a double-quoted
     * string, which becomes an identifier when the server runs with {@code ANSI_QUOTES}; treating it as a potential
     * name only ever adds refusals.
     */
    private static boolean isIdentifier(Token token, DatabaseDialect dialect) {
        return token.type() == TokenType.WORD
                || token.type() == TokenType.QUOTED_IDENT
                || (token.type() == TokenType.STRING && dialect.lexerRules().doubleQuotesAreStrings()
                        && token.text().startsWith("\""));
    }

    private static SpringLensException unsafe(Token token) {
        String text = token.text();
        if (text.startsWith("/*")) {
            return new SpringLensException(ErrorCodes.INVALID_SQL,
                    "Executable comments (/*! ... */, /*M! ... */) are not allowed: the server runs their content.",
                    SELECT_HINT);
        }
        if (text.startsWith("\"") || text.startsWith("'") || text.startsWith("`")) {
            return new SpringLensException(ErrorCodes.INVALID_SQL,
                    "SQL query contains an unterminated literal or identifier, or a literal whose end depends on "
                            + "the server backslash setting (e.g. \\').",
                    "Escape quotes by doubling them ('') instead of using a backslash.");
        }
        return new SpringLensException(ErrorCodes.INVALID_SQL,
                "SQL query contains an unterminated or ambiguous literal or comment.", SELECT_HINT);
    }

    private static boolean isSymbol(Token token, String symbol) {
        return token.type() == TokenType.SYMBOL && token.text().equals(symbol);
    }

    private static boolean isFollowedBy(List<Token> tokens, int index, String symbol) {
        return index + 1 < tokens.size() && isSymbol(tokens.get(index + 1), symbol);
    }

    private static boolean isWord(List<Token> tokens, int index, String word) {
        return index < tokens.size() && tokens.get(index).type() == TokenType.WORD
                && tokens.get(index).text().equalsIgnoreCase(word);
    }

    private static String lower(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private static String unquoteIdentifier(String quoted) {
        if (quoted.length() >= 2) {
            char q = quoted.charAt(0);
            if ((q == '"' || q == '`') && quoted.charAt(quoted.length() - 1) == q) {
                String inner = quoted.substring(1, quoted.length() - 1);
                return inner.replace(String.valueOf(q) + q, String.valueOf(q));
            }
        }
        return quoted;
    }
}
