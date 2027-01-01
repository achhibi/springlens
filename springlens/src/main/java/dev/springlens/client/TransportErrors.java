package dev.springlens.client;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;

/**
 * Converts transport exceptions into short, secret-free messages. Never includes URL,
 * header, or configuration details.
 */
public final class TransportErrors {

    private TransportErrors() {
    }

    /**
     * Walks the exception cause chain to produce a readable and stable pattern
     * (timeout, connection refused, unknown host...). The result contains only fixed labels
     * and, as a last resort, the simple class name of the exception.
     *
     * @param throwable transport exception, never {@code null} in practice
     * @return a short message in English (for example {@code Request timed out})
     */
    public static String describe(Throwable throwable) {
        Throwable current = throwable;
        int guard = 0;
        while (current != null && guard++ < 12) {
            if (current instanceof HttpTimeoutException || current instanceof SocketTimeoutException
                    || current instanceof TimeoutException) {
                return "Request timed out";
            }
            if (current instanceof ConnectException) {
                return "Connection refused or unreachable target";
            }
            if (current instanceof NoRouteToHostException) {
                return "No route to host";
            }
            if (current instanceof UnknownHostException) {
                return "Unknown host";
            }
            String simpleName = current.getClass().getSimpleName();
            if (simpleName.contains("Timeout")) {
                return "Request timed out";
            }
            if (simpleName.contains("Connect") && current.getCause() == null) {
                return "Connection failed";
            }
            current = current.getCause();
        }
        return "Connection failed (" + throwable.getClass().getSimpleName() + ")";
    }
}
