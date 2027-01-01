package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

class SqlLogParserTest {

    private final SqlLogParser parser = new SqlLogParser(JsonMapper.builder().build());

    private static String bootLine(String level, String logger, String message) {
        return "2026-12-29 17:00:00.123 " + level + " 12345 --- [orders] [http-nio-8080-exec-1] " + logger + " : "
                + message;
    }

    @Test
    void parsesSingleLineHibernateSqlAndIgnoresBindParameters() {
        List<String> lines = List.of(
                bootLine("DEBUG", "org.hibernate.SQL",
                        "select o1_0.id, o1_0.status from orders o1_0 where o1_0.id=?"),
                bootLine("TRACE", "org.hibernate.orm.jdbc.bind", "binding parameter (1:BIGINT) <- [42]"),
                bootLine("INFO", "com.example.OrderService", "order loaded"));

        assertThat(parser.parse(lines))
                .containsExactly("select o1_0.id, o1_0.status from orders o1_0 where o1_0.id = ?");
    }

    @Test
    void parsesPrettyPrintedMultiLineHibernateSqlAndStopsAtNextEvent() {
        List<String> lines = List.of(
                bootLine("DEBUG", "org.hibernate.SQL", ""),
                "    select",
                "        o1_0.id,",
                "        o1_0.status",
                "    from",
                "        orders o1_0",
                "    where",
                "        o1_0.id=42",
                bootLine("DEBUG", "org.hibernate.SQL",
                        "select o1_0.product_id from order_items o1_0 where o1_0.order_id=42"),
                bootLine("TRACE", "org.hibernate.orm.jdbc.bind", "binding parameter (1:BIGINT) <- [42]"),
                bootLine("INFO", "com.example.OrderService", "done"));

        assertThat(parser.parse(lines)).containsExactly(
                "select o1_0.id, o1_0.status from orders o1_0 where o1_0.id = ?",
                "select o1_0.product_id from order_items o1_0 where o1_0.order_id = ?");
    }

    @Test
    void flushesPendingHibernateStatementWhenAnApplicationLogArrives() {
        List<String> lines = List.of(
                bootLine("DEBUG", "org.hibernate.SQL", "select * from users where id = 1"),
                bootLine("WARN", "com.example.Service", "something happened"));

        assertThat(parser.parse(lines)).containsExactly("select * from users where id = ?");
    }

    @Test
    void parsesLegacyHibernatePrefixWithAndWithoutTimestamp() {
        assertThat(parser.parse(List.of(
                bootLine("DEBUG", "org.hibernate.SQL", "Hibernate: select * from users where id = 7"))))
                .containsExactly("select * from users where id = ?");

        assertThat(parser.parse(List.of(
                "Hibernate: select u1_0.id from users u1_0 where u1_0.email = 'alice@example.com'")))
                .containsExactly("select u1_0.id from users u1_0 where u1_0.email = ?");

        // Legacy prefix in a custom log pattern with the level first.
        assertThat(parser.parse(List.of(
                "DEBUG [main] org.hibernate.SQL - Hibernate: select count(*) from orders")))
                .containsExactly("select count(*) from orders");
    }

    @Test
    void parsesDatasourceProxyQueryJsonArraysAndIgnoresParams() {
        List<String> lines = List.of(
                bootLine("DEBUG", "net.ttddyy.dsproxy.listener.logging.SLF4JQueryLoggingListener", "Name:Orders"),
                bootLine("DEBUG", "net.ttddyy.dsproxy.listener.logging.SLF4JQueryLoggingListener",
                        "Query:[\"select * from orders where id = ?\",\"select * from order_items where order_id = ?\"] Params:[(1)]"),
                bootLine("DEBUG", "net.ttddyy.dsproxy.listener.logging.SLF4JQueryLoggingListener", "Params:[(1)]"),
                bootLine("DEBUG", "net.ttddyy.dsproxy.listener.logging.SLF4JQueryLoggingListener", "Time:3"));

        assertThat(parser.parse(lines)).containsExactly(
                "select * from orders where id = ?",
                "select * from order_items where order_id = ?");
    }

    @Test
    void parsesDatasourceProxyLinesWithoutTimestampAndHandlesBracketsInsideStrings() {
        List<String> lines = List.of(
                "Query:[\"select * from t where payload = 'a]b' and id = 5\"] Params:[(5)]",
                "Query:[\"select * from t where id = 9\"]");

        assertThat(parser.parse(lines)).containsExactly(
                "select * from t where payload = ? and id = ?",
                "select * from t where id = ?");
    }

    @Test
    void ignoresMalformedDatasourceProxyPayload() {
        assertThat(parser.parse(List.of("Query:[\"select * from t where id = 1\""))).isEmpty();
        assertThat(parser.parse(List.of("Query:[not-json]"))).isEmpty();
    }

    @Test
    void parsesJdbcTemplateStatements() {
        List<String> lines = List.of(
                bootLine("DEBUG", "org.springframework.jdbc.core.JdbcTemplate",
                        "Executing prepared SQL statement [select * from users where email = 'bob@example.com']"),
                bootLine("DEBUG", "org.springframework.jdbc.core.JdbcTemplate",
                        "Executing SQL statement [select count(*) from orders where status = 'NEW']"));

        assertThat(parser.parse(lines)).containsExactly(
                "select * from users where email = ?",
                "select count(*) from orders where status = ?");
    }

    @Test
    void parsesHibernateSlowQueryLogs() {
        List<String> lines = List.of(
                bootLine("WARN", "org.hibernate.SQL_SLOW",
                        "Slow query took 1250 milliseconds [select * from big_table where x = 1 and y = 'z']"));

        assertThat(parser.parse(lines)).containsExactly("select * from big_table where x = ? and y = ?");
    }

    @Test
    void recognizesCustomPatternAndAbbreviatedHibernateLogger() {
        List<String> lines = List.of(
                "2026-12-29 17:00:00.456 DEBUG [http-1] o.h.sql - select * from orders where id = 2",
                "2026-12-29 17:00:00.457 DEBUG [http-1] org.hibernate.SQL - select * from orders where id = 3");

        assertThat(parser.parse(lines)).containsExactly(
                "select * from orders where id = ?",
                "select * from orders where id = ?");
    }

    @Test
    void stripsAnsiEscapeSequencesAndCarriageReturns() {
        String line = "\u001B[32m" + bootLine("DEBUG", "org.hibernate.SQL",
                "select * from orders where id = 5") + "\u001B[0m\r";

        assertThat(parser.parse(List.of(line))).containsExactly("select * from orders where id = ?");
    }

    @Test
    void returnsEmptyForNullOrBlankInputsAndIgnoresNoise() {
        assertThat(parser.parse(null)).isEmpty();
        assertThat(parser.parse(List.of())).isEmpty();
        assertThat(parser.parse(Arrays.asList(null, "   ", "\t"))).isEmpty();
        assertThat(parser.parse(List.of(
                bootLine("INFO", "com.example.App", "started"),
                bootLine("TRACE", "org.hibernate.orm.jdbc.bind", "binding parameter (1:VARCHAR) <- [hello]"))))
                .isEmpty();
    }

    @Test
    void normalizesValuesOutOfLoggedStatements() {
        List<String> lines = List.of(
                bootLine("DEBUG", "org.hibernate.SQL",
                        "insert into audit_log (id, actor, action) values (10, 'alice@example.com', 'delete')"));

        assertThat(parser.parse(lines))
                .containsExactly("insert into audit_log(id, actor, action) values (?, ?, ?)");
    }
}
