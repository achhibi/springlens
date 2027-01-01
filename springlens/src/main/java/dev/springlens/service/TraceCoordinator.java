package dev.springlens.service;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;

/**
 * Sérialise de bout en bout les opérations sensibles à la fenêtre de log
 * ({@code trace_endpoint_sql}, {@code debug_burst}, {@code trace_endpoint_logs} et
 * {@code diagnose_endpoint}).
 *
 * <p>Cela garantit que la fenêtre de lecture du fichier de log et les changements temporaires de
 * niveau de log d'une opération ne sont pas perturbés par une autre opération SpringLens
 * concurrente. Le verrou est équitable ({@link ReentrantLock#ReentrantLock(boolean)}) et libéré
 * dans un {@code finally}. Les autres outils ({@code explain_sql_query},
 * {@code inspect_db_schema}, {@code inspect_spring_context}, {@code inspect_actuator_metrics},
 * {@code inspect_threads}, {@code inspect_loggers}, {@code diagnose_setup},
 * {@code inspect_db_activity}, {@code inspect_db_stats}, {@code inspect_top_queries},
 * {@code suggest_indexes}) ne sont pas verrouillés.</p>
 */
@Component
public class TraceCoordinator {

    /** Maximum time (in seconds) a caller waits for the exclusive lock. */
    public static final long LOCK_TIMEOUT_SECONDS = 5;

    private final ReentrantLock lock = new ReentrantLock(true);
    private final long timeoutSeconds;

    /**
     * Creates the coordinator with a fair lock and the default {@value #LOCK_TIMEOUT_SECONDS} second timeout.
     */
    public TraceCoordinator() {
        this(LOCK_TIMEOUT_SECONDS);
    }

    /**
     * Creates the coordinator with an explicit lock wait timeout.
     *
     * @param timeoutSeconds maximum time to wait for the lock, in seconds
     */
    public TraceCoordinator(long timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    /**
     * Runs an action while holding the exclusive lock.
     *
     * @param action action to run
     * @param <T> result type
     * @return the action result
     * @throws SpringLensException code {@link ErrorCodes#TRACE_BUSY} if the lock cannot be acquired within the
     *         timeout or the waiting thread is interrupted
     */
    public <T> T runExclusive(Supplier<T> action) {
        boolean acquired;
        try {
            acquired = lock.tryLock(timeoutSeconds, TimeUnit.SECONDS);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SpringLensException(ErrorCodes.TRACE_BUSY,
                    "Interrupted while waiting for another SpringLens log-window operation.",
                    "Retry once the other trace or burst operation has finished.");
        }
        if (!acquired) {
            throw new SpringLensException(ErrorCodes.TRACE_BUSY,
                    "Another SpringLens log-window operation is still running (waited " + timeoutSeconds + "s).",
                    "Retry once the other trace or burst operation has finished.");
        }
        try {
            return action.get();
        }
        finally {
            lock.unlock();
        }
    }
}
