package dev.springlens.client;

import tools.jackson.databind.node.ObjectNode;

/**
 * Result of an HTTP call to the target application.
 *
 * @param statusCode HTTP status code, or {@code null} if the request could not be sent or
 *        no response was received
 * @param durationMs wall-clock duration of the call in milliseconds
 * @param responsePreview masked and bounded text preview of the response body ({@code null} if
 *        no body)
 * @param responsePreviewTruncated {@code true} if the preview was truncated or the body was
 *        binary or too large
 * @param transportError human-readable description of a transport error ({@code null} on
 *        success)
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
