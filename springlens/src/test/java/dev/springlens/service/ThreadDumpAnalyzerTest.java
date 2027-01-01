package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.springlens.service.ThreadDumpAnalyzer.ThreadRef;

class ThreadDumpAnalyzerTest {

    @Test
    void returnsNoCyclesWhenThereIsNoWaitChain() {
        List<ThreadRef> threads = List.of(
                new ThreadRef(1, "main", -1),
                new ThreadRef(2, "worker", -1),
                new ThreadRef(3, "blocked", 99));

        assertThat(ThreadDumpAnalyzer.deadlockCycles(threads)).isEmpty();
        assertThat(ThreadDumpAnalyzer.deadlockCycles(List.of())).isEmpty();
        assertThat(ThreadDumpAnalyzer.deadlockCycles(null)).isEmpty();
    }

    @Test
    void detectsTwoThreadDeadlockOnceWithCanonicalStart() {
        List<ThreadRef> threads = List.of(
                new ThreadRef(10, "thread-b", 5),
                new ThreadRef(5, "thread-a", 10));

        List<List<String>> cycles = ThreadDumpAnalyzer.deadlockCycles(threads);

        assertThat(cycles).hasSize(1);
        assertThat(cycles.get(0)).containsExactly("thread-a", "thread-b");
    }

    @Test
    void detectsThreeThreadCycleAndDeduplicatesRotations() {
        List<ThreadRef> threads = List.of(
                new ThreadRef(3, "c", 2),
                new ThreadRef(2, "b", 1),
                new ThreadRef(1, "a", 3));

        List<List<String>> cycles = ThreadDumpAnalyzer.deadlockCycles(threads);

        assertThat(cycles).hasSize(1);
        assertThat(cycles.get(0)).containsExactly("a", "c", "b");
    }

    @Test
    void detectsSeparateCyclesAndIgnoresChainsLeadingIntoCycles() {
        List<ThreadRef> threads = List.of(
                new ThreadRef(1, "a", 2),
                new ThreadRef(2, "b", 1),
                new ThreadRef(3, "waiter", 1),
                new ThreadRef(4, "c", 5),
                new ThreadRef(5, "d", 4));

        List<List<String>> cycles = ThreadDumpAnalyzer.deadlockCycles(threads);

        assertThat(cycles).hasSize(2);
        assertThat(cycles).containsExactlyInAnyOrder(
                List.of("a", "b"),
                List.of("c", "d"));
    }

    @Test
    void detectsSelfLockCycleAndFallsBackToIdWhenNameIsMissing() {
        List<ThreadRef> threads = List.of(
                new ThreadRef(7, null, 7),
                new ThreadRef(8, "other", 7));

        List<List<String>> cycles = ThreadDumpAnalyzer.deadlockCycles(threads);

        assertThat(cycles).hasSize(1);
        assertThat(cycles.get(0)).containsExactly("7");
    }
}
