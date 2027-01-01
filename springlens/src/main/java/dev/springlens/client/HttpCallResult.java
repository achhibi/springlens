package dev.springlens.client;

import tools.jackson.databind.node.ObjectNode;

/**
 * Résultat d'un appel HTTP vers l'application cible.
 *
 * @param statusCode statut HTTP, ou {@code null} si la requête n'a pas pu être envoyée ou
 *        qu'aucune réponse n'est arrivée
 * @param durationMs durée murale de l'appel en millisecondes
 * @param responsePreview aperçu textuel masqué et borné du corps de réponse ({@code null} si
 *        aucun corps)
 * @param responsePreviewTruncated {@code true} si l'aperçu a été raccourci ou si le corps était
 *        binaire ou trop volumineux
 * @param transportError description lisible d'une erreur de transport ({@code null} en cas de
 *        succès)
 */
public record HttpCallResult(
        Integer statusCode,
        long durationMs,
        String responsePreview,
        boolean responsePreviewTruncated,
        String transportError) {

    /**
     * Indique si l'appel a échoué au niveau transport (aucune réponse HTTP reçue).
     *
     * @return {@code true} si {@link #transportError()} est non nul
     */
    public boolean transportFailed() {
        return transportError != null;
    }

    /**
     * Indique si une réponse HTTP a été reçue.
     *
     * @return {@code true} si un statut HTTP est disponible
     */
    public boolean hasHttpResponse() {
        return statusCode != null;
    }

    /**
     * Writes {@code httpStatus} (JSON {@code null} without response), {@code durationMs} and, on
     * transport failure, {@code httpError}. Shared by every tool that calls the target so that the
     * JSON contract stays identical.
     *
     * @param out object receiving the fields
     */
    public void writeStatusTo(ObjectNode out) {
        if (statusCode == null) {
            out.putNull("httpStatus");
        }
        else {
            out.put("httpStatus", statusCode);
        }
        out.put("durationMs", durationMs);
        if (transportFailed()) {
            out.put("httpError", transportError);
        }
    }

    /**
     * Writes {@code responsePreview} and {@code responsePreviewTruncated} when a non-empty
     * preview exists; writes nothing otherwise.
     *
     * @param out object receiving the fields
     */
    public void writePreviewTo(ObjectNode out) {
        if (responsePreview != null && !responsePreview.isEmpty()) {
            out.put("responsePreview", responsePreview);
            out.put("responsePreviewTruncated", responsePreviewTruncated);
        }
    }
}
