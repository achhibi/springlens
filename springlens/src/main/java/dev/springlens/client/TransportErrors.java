package dev.springlens.client;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;

/**
 * Convertit les exceptions de transport en messages courts et sans secret. N'inclut jamais
 * d'URL, de header ni de détail de configuration.
 */
public final class TransportErrors {

    private TransportErrors() {
    }

    /**
     * Parcourt la chaîne des causes d'une exception pour produire un motif lisible et stable
     * (timeout, connexion refusée, hôte inconnu...). Le résultat ne contient que des libellés
     * fixes et, en dernier recours, le nom simple de la classe d'exception.
     *
     * @param throwable exception de transport, jamais {@code null} en pratique
     * @return un message court en anglais (par exemple {@code Request timed out})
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
