package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SqlNormalizerTest {

    @Test
    void replacesStringAndNumericLiteralsAndLowercasesKeywords() {
        String sql = "SELECT  *  FROM users WHERE id = 42 AND name = 'Alice' AND active = true";
        assertThat(SqlNormalizer.normalize(sql))
                .isEqualTo("select * from users where id = ? and name = ? and active = true");
    }

    @Test
    void handlesEscapedQuotesEStringsAndQuotesInsideLiterals() {
        assertThat(SqlNormalizer.normalize("select 'O''Reilly' as name")).isEqualTo("select ? as name");
        assertThat(SqlNormalizer.normalize("select 'it''s; drop table x' as txt")).isEqualTo("select ? as txt");
        assertThat(SqlNormalizer.normalize("select E'it\\'s' as txt")).isEqualTo("select ? as txt");
        assertThat(SqlNormalizer.normalize("select 'delete from users' as txt")).isEqualTo("select ? as txt");
    }

    @Test
    void replacesDollarQuotedStrings() {
        assertThat(SqlNormalizer.normalize("select $$hello 'world'$$, $tag$update delete$tag$ from t"))
                .isEqualTo("select ?, ? from t");
        assertThat(SqlNormalizer.normalize("select $fn$select 1; $fn$")).isEqualTo("select ?");
    }

    @Test
    void handlesNumbersDecimalsNegativeNumbersAndExistingPlaceholders() {
        assertThat(SqlNormalizer.normalize("select * from t where a in (1, 2.5, -3, .5, +4) and b = ?"))
                .isEqualTo("select * from t where a in (?, ?, ?, ?, ?) and b = ?");
        assertThat(SqlNormalizer.normalize("select * from t where id = -42 and ratio > 1e10"))
                .isEqualTo("select * from t where id = ? and ratio > ?");
        assertThat(SqlNormalizer.normalize("select * from t where a=-1 and b = - 2"))
                .isEqualTo("select * from t where a = ? and b = - ?");
    }

    @Test
    void preservesQuotedIdentifiersAndAliasesWithDigits() {
        assertThat(SqlNormalizer.normalize("SELECT \"UserId\", \"update\" FROM \"OrderItems\" WHERE u1_0.id = 5"))
                .isEqualTo("select \"UserId\", \"update\" from \"OrderItems\" where u1_0.id = ?");
        assertThat(SqlNormalizer.normalize("select o1_0.id, o1_0.status from orders o1_0 where o1_0.status = 'PAID'"))
                .isEqualTo("select o1_0.id, o1_0.status from orders o1_0 where o1_0.status = ?");
    }

    @Test
    void removesCommentsCompactsWhitespaceAndDropsTrailingSemicolon() {
        assertThat(SqlNormalizer.normalize("  SELECT /* block comment */ id -- line comment\n FROM t WHERE a=?  AND b IN (?, ?) ; "))
                .isEqualTo("select id from t where a = ? and b in (?, ?)");
        assertThat(SqlNormalizer.normalize("select 1;\n;")).isEqualTo("select ?");
    }

    @Test
    void formatsOperatorsCastsFunctionsAndCommasCompactly() {
        assertThat(SqlNormalizer.normalize("select count(*), coalesce(a, b) from t where x::text = 'a' and y <> 3"))
                .isEqualTo("select count(*), coalesce(a, b) from t where x::text = ? and y <> ?");
        assertThat(SqlNormalizer.normalize("select payload->>'name', payload #>> '{a,b}' from events"))
                .isEqualTo("select payload ->> ?, payload #>> ? from events");
        assertThat(SqlNormalizer.normalize("select * from t where a>=10 and b<=20 and c!=30"))
                .isEqualTo("select * from t where a >= ? and b <= ? and c != ?");
    }

    @Test
    void neverLeavesOriginalLiteralsInTheNormalizedForm() {
        String normalized = SqlNormalizer.normalize(
                "select * from users where email = 'alice@example.com' and password_hash = 'secret-hash' and id = 987654");
        assertThat(normalized)
                .doesNotContain("alice@example.com", "secret-hash", "987654")
                .isEqualTo("select * from users where email = ? and password_hash = ? and id = ?");
    }

    @Test
    void handlesNullBlankAndCommentOnlyInput() {
        assertThat(SqlNormalizer.normalize(null)).isEmpty();
        assertThat(SqlNormalizer.normalize("   ")).isEmpty();
        assertThat(SqlNormalizer.normalize("-- nothing\n/* here */")).isEmpty();
    }
}
