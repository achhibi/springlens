package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.springlens.service.LogLineParser.LogEntry;

class LogLineParserTest {

    private final LogLineParser parser = new LogLineParser();

    @Test
    void parsesSpringBootDefaultFormatWithPidThreadsAndLogger() {
        List<LogEntry> entries = parser.parse(List.of(
                "2026-12-29 17:00:00.123 DEBUG 4242 --- [orders-app] [http-nio-8080-exec-1] "
                        + "c.e.OrderService : loading order 42"), false);

        assertThat(entries).hasSize(1);
        LogEntry entry = entries.get(0);
        assertThat(entry.timestamp()).isEqualTo("2026-12-29 17:00:00.123");
        assertThat(entry.level()).isEqualTo("DEBUG");
        assertThat(entry.logger()).isEqualTo("c.e.OrderService");
        assertThat(entry.message()).isEqualTo("loading order 42");
        assertThat(entry.stackTrace()).isEmpty();
        assertThat(entry.rootCause()).isNull();
    }

    @Test
    void parsesLevelFirstFormatsAndPlainLinesAsOther() {
        List<LogEntry> entries = parser.parse(List.of(
                "2026-12-29T17:00:00.123Z WARN 9 --- [app] [main] com.example.Payment : retry scheduled",
                "ERROR [worker-1] com.example.Worker : job failed",
                "INFO com.example.Boot - started",
                "plain line without a recognisable header"), false);

        assertThat(entries).hasSize(4);
        assertThat(entries.get(0).timestamp()).isEqualTo("2026-12-29T17:00:00.123Z");
        assertThat(entries.get(0).level()).isEqualTo("WARN");
        assertThat(entries.get(0).logger()).isEqualTo("com.example.Payment");
        assertThat(entries.get(1).level()).isEqualTo("ERROR");
        assertThat(entries.get(1).logger()).isEqualTo("com.example.Worker");
        assertThat(entries.get(1).message()).isEqualTo("job failed");
        assertThat(entries.get(2).level()).isEqualTo("INFO");
        assertThat(entries.get(2).logger()).isEqualTo("com.example.Boot");
        assertThat(entries.get(2).message()).isEqualTo("started");
        assertThat(entries.get(3).level()).isEqualTo("OTHER");
        assertThat(entries.get(3).logger()).isNull();
        assertThat(entries.get(3).message()).isEqualTo("plain line without a recognisable header");
    }

    @Test
    void groupsStackTraceLinesAndKeepsDeepestCausedByAsRootCause() {
        List<LogEntry> entries = parser.parse(List.of(
                "2026-12-29 17:00:00.123 ERROR 1 --- [app] [exec-1] c.e.OrderService : request failed",
                "java.lang.IllegalStateException: outer failure",
                "\tat com.example.OrderService.load(OrderService.java:42)",
                "Caused by: java.sql.SQLException: connection reset",
                "\tat com.example.Repo.find(Repo.java:10)",
                "Caused by: java.net.SocketException: broken pipe",
                "\tat java.base/sun.nio.ch.write(Socket.java:12)",
                "2026-12-29 17:00:00.124 INFO 1 --- [app] [exec-1] c.e.OrderService : recovered"), true);

        assertThat(entries).hasSize(2);
        LogEntry failed = entries.get(0);
        assertThat(failed.stackTrace()).hasSize(6);
        assertThat(failed.stackTraceTruncated()).isFalse();
        assertThat(failed.rootCause()).isEqualTo("java.net.SocketException: broken pipe");
        assertThat(entries.get(1).message()).isEqualTo("recovered");
        assertThat(entries.get(1).stackTrace()).isEmpty();
    }

    @Test
    void dropsStackTraceAndRootCauseWhenIncludeStackTraceIsFalse() {
        List<LogEntry> entries = parser.parse(List.of(
                "2026-12-29 17:00:00.123 ERROR 1 --- [app] [exec-1] c.e.OrderService : request failed",
                "java.lang.IllegalStateException: outer failure",
                "\tat com.example.OrderService.load(OrderService.java:42)",
                "Caused by: java.sql.SQLException: connection reset"), false);

        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).stackTrace()).isEmpty();
        assertThat(entries.get(0).rootCause()).isNull();
    }

    @Test
    void capsStackTraceAtMaxStackLinesAndFlagsTruncation() {
        List<String> lines = new ArrayList<>();
        lines.add("2026-12-29 17:00:00.123 ERROR 1 --- [app] [main] c.e.Worker : boom");
        lines.add("java.lang.RuntimeException: boom");
        for (int i = 0; i < LogLineParser.MAX_STACK_LINES + 5; i++) {
            lines.add("\tat com.example.Worker.step" + i + "(Worker.java:" + (i + 1) + ")");
        }

        List<LogEntry> entries = parser.parse(lines, true);

        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).stackTrace()).hasSize(LogLineParser.MAX_STACK_LINES);
        assertThat(entries.get(0).stackTraceTruncated()).isTrue();
        assertThat(entries.get(0).rootCause()).isEqualTo("java.lang.RuntimeException: boom");
    }

    @Test
    void stripsAnsiSequencesAndHandlesCrLfAndNullLines() {
        List<String> lines = new ArrayList<>();
        lines.add("\u001B[32m2026-12-29 17:00:00.123 INFO 1 --- [app] [main] c.e.App : started\u001B[0m\r");
        lines.add(null);
        lines.add("");

        List<LogEntry> entries = parser.parse(lines, true);

        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).level()).isEqualTo("INFO");
        assertThat(entries.get(0).message()).isEqualTo("started");
    }

    @Test
    void normalizationAndSeverityRanksAreStable() {
        assertThat(LogLineParser.normalizeLevel(" debug ")).isEqualTo("DEBUG");
        assertThat(LogLineParser.normalizeLevel(null)).isEqualTo("OTHER");
        assertThat(LogLineParser.severityRank("trace")).isZero();
        assertThat(LogLineParser.severityRank("DEBUG")).isEqualTo(1);
        assertThat(LogLineParser.severityRank("INFO")).isEqualTo(2);
        assertThat(LogLineParser.severityRank("WARN")).isEqualTo(3);
        assertThat(LogLineParser.severityRank("ERROR")).isEqualTo(4);
        assertThat(LogLineParser.severityRank("FATAL")).isEqualTo(4);
        assertThat(LogLineParser.severityRank("OTHER")).isEqualTo(-1);
    }
}
