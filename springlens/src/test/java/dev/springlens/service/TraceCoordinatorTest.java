package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;

class TraceCoordinatorTest {

    @Test
    void runsTheActionAndReleasesTheLock() {
        TraceCoordinator coordinator = new TraceCoordinator(1);

        assertThat(coordinator.runExclusive(() -> "a")).isEqualTo("a");
        assertThat(coordinator.runExclusive(() -> "b")).isEqualTo("b");
    }

    @Test
    void releasesTheLockWhenTheActionThrows() {
        TraceCoordinator coordinator = new TraceCoordinator(1);

        catchThrowableOfType(() -> coordinator.runExclusive(() -> {
            throw new IllegalStateException("boom");
        }), IllegalStateException.class);

        assertThat(coordinator.runExclusive(() -> "ok")).isEqualTo("ok");
    }

    @Test
    void failsWithTraceBusyWhenTheLockIsHeldLongerThanTheTimeout() throws Exception {
        TraceCoordinator coordinator = new TraceCoordinator(1);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<String> holder = pool.submit(() -> coordinator.runExclusive(() -> {
                holding.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                }
                catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return "held";
            }));
            assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue();

            SpringLensException ex = catchThrowableOfType(() -> coordinator.runExclusive(() -> "late"),
                    SpringLensException.class);

            assertThat(ex).isNotNull();
            assertThat(ex.getCode()).isEqualTo(ErrorCodes.TRACE_BUSY);
            release.countDown();
            assertThat(holder.get(5, TimeUnit.SECONDS)).isEqualTo("held");
        }
        finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void serializesConcurrentActions() throws Exception {
        TraceCoordinator coordinator = new TraceCoordinator(10);
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<?>[] futures = new Future<?>[8];
            for (int i = 0; i < futures.length; i++) {
                futures[i] = pool.submit(() -> coordinator.runExclusive(() -> {
                    maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    try {
                        Thread.sleep(10);
                    }
                    catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    inside.decrementAndGet();
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        }
        finally {
            pool.shutdownNow();
        }
        assertThat(maxInside.get()).isEqualTo(1);
    }
}
