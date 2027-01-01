package dev.springlens.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.springlens.security.SqlLexer.Token;
import dev.springlens.security.SqlLexer.TokenType;
import dev.springlens.service.dialect.LexerRules;

class SqlLexerTest {

    @Test
    void defaultOverloadKeepsLenientPostgresBehaviour() {
        assertThat(words(SqlLexer.tokenize("SELECT 1 /* a /* nested */ still comment */ FROM t"))).containsExactly("SELECT", "FROM", "t");
        assertThat(types(SqlLexer.tokenize("SELECT E'it\\'s', $t$ x $t$, \"id\""))).containsExactly(
                TokenType.WORD, TokenType.STRING, TokenType.SYMBOL, TokenType.STRING, TokenType.SYMBOL, TokenType.QUOTED_IDENT);
        // Lenient mode never reports UNSAFE: the normalizer must still produce output for broken log lines.
        assertThat(types(SqlLexer.tokenize("SELECT 'unterminated"))).doesNotContain(TokenType.UNSAFE);
        assertThat(types(SqlLexer.tokenize("SELECT '\\' , 1"))).doesNotContain(TokenType.UNSAFE);
    }

    @Test
    void postgresStrictModeNestsCommentsAndRefusesAmbiguousOrUnterminatedConstructs() {
        assertThat(words(SqlLexer.tokenize("SELECT /* /* */ pg_sleep(1) */ 1", LexerRules.POSTGRESQL)))
                .containsExactly("SELECT");
        assertThat(last(SqlLexer.tokenize("SELECT 1 /* open", LexerRules.POSTGRESQL)).type()).isEqualTo(TokenType.UNSAFE);
        assertThat(last(SqlLexer.tokenize("SELECT $a$ open", LexerRules.POSTGRESQL)).type()).isEqualTo(TokenType.UNSAFE);
        // With standard_conforming_strings=off the literal would continue past the quote.
        assertThat(last(SqlLexer.tokenize("SELECT '\\' , 1 -- ' , pg_sleep(5)", LexerRules.POSTGRESQL)).type())
                .isEqualTo(TokenType.UNSAFE);
        assertThat(types(SqlLexer.tokenize("SELECT 'a\\b', 'it''s'", LexerRules.POSTGRESQL))).doesNotContain(TokenType.UNSAFE);
    }

    @Test
    void mysqlRulesFollowTheServerLexer() {
        List<Token> tokens = SqlLexer.tokenize("SELECT `select`, 'a' # sleep(1)\n FROM t", LexerRules.MYSQL);
        assertThat(types(tokens)).containsExactly(TokenType.WORD, TokenType.QUOTED_IDENT, TokenType.SYMBOL,
                TokenType.STRING, TokenType.WORD, TokenType.WORD);
        // Block comments do not nest: what follows the first */ is SQL.
        assertThat(words(SqlLexer.tokenize("SELECT /* /* */ sleep(1) */", LexerRules.MYSQL))).contains("sleep");
        // "--" without a following space is arithmetic, not a comment.
        assertThat(words(SqlLexer.tokenize("SELECT 1--sleep(5)", LexerRules.MYSQL))).contains("sleep");
        assertThat(words(SqlLexer.tokenize("SELECT 1 -- sleep(5)", LexerRules.MYSQL))).doesNotContain("sleep");
        // Executable comments are reported, never skipped.
        assertThat(last(SqlLexer.tokenize("SELECT 1 /*!50000 , sleep(5) */", LexerRules.MYSQL)).type()).isEqualTo(TokenType.UNSAFE);
        assertThat(last(SqlLexer.tokenize("SELECT 1 /*M! , sleep(5) */", LexerRules.MYSQL)).type()).isEqualTo(TokenType.UNSAFE);
        assertThat(types(SqlLexer.tokenize("SELECT /*+ BKA(t) */ 1", LexerRules.MYSQL))).doesNotContain(TokenType.UNSAFE);
        // Double-quoted text is a string; dollar quoting does not exist.
        assertThat(types(SqlLexer.tokenize("SELECT \"x\"", LexerRules.MYSQL))).containsExactly(TokenType.WORD, TokenType.STRING);
        assertThat(words(SqlLexer.tokenize("SELECT $a$, sleep(1), $a$", LexerRules.MYSQL))).contains("sleep");
    }

    @Test
    void mysqlRefusesLiteralsWhoseEndDependsOnNoBackslashEscapes() {
        assertThat(last(SqlLexer.tokenize("SELECT 'it\\'s'", LexerRules.MYSQL)).type()).isEqualTo(TokenType.UNSAFE);
        assertThat(last(SqlLexer.tokenize("SELECT \"a\\\" , sleep(1) -- \"", LexerRules.MYSQL)).type()).isEqualTo(TokenType.UNSAFE);
        assertThat(types(SqlLexer.tokenize("SELECT 'it''s', 'a\\nb'", LexerRules.MYSQL))).doesNotContain(TokenType.UNSAFE);
    }

    @Test
    void oracleAlternativeQuotingIsOneLiteral() {
        for (String literal : List.of("q'[it's ] , dbms_lock.sleep(1) ]'", "Q'{a'}'", "q'(x)'", "q'<y>'", "q'!z'!'",
                "nq'[national ' ]'")) {
            List<Token> tokens = SqlLexer.tokenize("SELECT " + literal + " FROM dual", LexerRules.ORACLE);
            assertThat(types(tokens)).as(literal).containsExactly(TokenType.WORD, TokenType.STRING, TokenType.WORD, TokenType.WORD);
        }
        // Without alternative quoting, q'{'}' would hide the rest of the line inside a fake literal.
        assertThat(words(SqlLexer.tokenize("SELECT q'{'}', dbms_lock.sleep(1) FROM dual", LexerRules.ORACLE)))
                .contains("dbms_lock", "sleep");
        assertThat(last(SqlLexer.tokenize("SELECT q'[open", LexerRules.ORACLE)).type()).isEqualTo(TokenType.UNSAFE);
        assertThat(last(SqlLexer.tokenize("SELECT q' x '", LexerRules.ORACLE)).type()).isEqualTo(TokenType.UNSAFE);
        // Oracle has neither nested comments nor backslash escapes.
        assertThat(words(SqlLexer.tokenize("SELECT /* /* */ x */", LexerRules.ORACLE))).contains("x");
        assertThat(types(SqlLexer.tokenize("SELECT 'C:\\' FROM dual", LexerRules.ORACLE))).doesNotContain(TokenType.UNSAFE);
        assertThat(types(SqlLexer.tokenize("SELECT N'x', \"ID\"", LexerRules.ORACLE))).containsExactly(
                TokenType.WORD, TokenType.WORD, TokenType.STRING, TokenType.SYMBOL, TokenType.QUOTED_IDENT);
    }

    private static List<TokenType> types(List<Token> tokens) {
        return tokens.stream().map(Token::type).toList();
    }

    private static List<String> words(List<Token> tokens) {
        return tokens.stream().filter(t -> t.type() == TokenType.WORD).map(Token::text).toList();
    }

    private static Token last(List<Token> tokens) {
        return tokens.get(tokens.size() - 1);
    }
}
