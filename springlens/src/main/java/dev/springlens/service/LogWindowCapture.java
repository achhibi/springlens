package dev.springlens.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.springlens.SpringLensException;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.TargetHttpClient;

/**
 * Capture atomique d'une fenêtre de log autour d'un appel HTTP : snapshot de la position du
 * fichier avant l'appel, appel de la cible, courte attente de vidage, puis lecture des seules
 * lignes ajoutées.
 *
 * <p>Le snapshot est pris avant l'appel et une erreur à ce moment-là est propagée sans appeler la
 * cible. Une erreur de lecture survenant après l'appel est journalisée en {@code WARN} et
 * renvoyée dans {@link Result#logError()} sans masquer le résultat HTTP. L'appelant doit détenir
 * le verrou {@link TraceCoordinator} pendant toute la capture.</p>
 */
public final class LogWindowCapture {

    private static final Logger log = LoggerFactory.getLogger(LogWindowCapture.class);

    private LogWindowCapture() {
    }

    /**
     * Résultat d'une capture : appel HTTP, lignes lues et éventuelle erreur de lecture du log.
     *
     * @param call résultat HTTP (jamais {@code null})
     * @param read lignes ajoutées, ou {@code null} si la lecture a échoué
     * @param logError erreur de lecture survenue après l'appel, ou {@code null}
     */
    public record Result(HttpCallResult call, LogTailService.ReadResult read, SpringLensException logError) {

        /**
         * Indique si de nouvelles lignes ont pu être lues.
         *
         * @return {@code true} si {@link #read()} est non nul
         */
        public boolean hasRead() {
            return read != null;
        }
    }

    /**
     * Exécute un appel HTTP encadré par une lecture incrémentale du fichier de log.
     *
     * @param targetHttpClient client HTTP cible
     * @param logTailService lecteur du fichier de log
     * @param request requête déjà validée par {@link TargetHttpClient#prepare}
     * @param maxLines nombre maximal de lignes lues
     * @param maxBytes nombre maximal d'octets lus
     * @return le résultat de la capture, jamais {@code null}
     * @throws SpringLensException si le snapshot du fichier de log échoue avant l'appel
     */
    public static Result capture(TargetHttpClient targetHttpClient, LogTailService logTailService,
            TargetHttpClient.PreparedRequest request, int maxLines, int maxBytes) {
        // Le snapshot doit être pris avant l'appel : s'il échoue, la cible n'est pas appelée.
        LogTailService.LogSnapshot snapshot = logTailService.snapshot();
        HttpCallResult call = targetHttpClient.execute(request);
        logTailService.settle();
        LogTailService.ReadResult read = null;
        SpringLensException logError = null;
        try {
            read = logTailService.readNew(snapshot, maxLines, maxBytes);
        }
        catch (SpringLensException ex) {
            logError = ex;
            log.warn("Could not read new log lines for {} {}: {}",
                    request.method(), request.uri().getPath(), ex.getMessage());
        }
        return new Result(call, read, logError);
    }
}
