package dev.springlens.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;

import dev.springlens.security.SecretMasker;

/**
 * Extrait un aperçu textuel borné et masqué du corps d'une réponse HTTP.
 *
 * <p>Règles :</p>
 * <ul>
 *   <li>un content-type binaire (ou un corps sans content-type contenant un octet NUL) n'est
 *       jamais renvoyé : seul un marqueur {@code [binary response omitted]} est produit ;</li>
 *   <li>au plus {@value #PREVIEW_READ_BYTES} octets sont lus, décodés en UTF-8 ;</li>
 *   <li>le texte est <strong>masqué avant d'être tronqué</strong> à {@value #PREVIEW_MAX_CHARS}
 *       caractères, pour qu'un secret ne soit jamais coupé en un fragment non masqué.</li>
 * </ul>
 */
public final class ResponsePreviewReader {

    /** Longueur maximale de l'aperçu textuel retourné. */
    public static final int PREVIEW_MAX_CHARS = 1024;

    private static final int PREVIEW_READ_BYTES = 4096;

    private ResponsePreviewReader() {
    }

    /**
     * Aperçu borné d'un corps de réponse.
     *
     * @param text texte masqué et tronqué (jamais {@code null}, éventuellement vide)
     * @param truncated {@code true} si le corps était binaire, plus grand que la limite de lecture
     *        ou si le texte masqué a été tronqué
     */
    public record Preview(String text, boolean truncated) {
    }

    /**
     * Lit l'aperçu d'une réponse HTTP. Le flux de réponse est consommé (ou drainé pour un
     * contenu binaire) et fermé.
     *
     * @param response réponse HTTP en cours d'échange
     * @return l'aperçu textuel masqué et son indicateur de troncature
     * @throws IOException si la lecture du corps échoue
     */
    public static Preview read(ClientHttpResponse response) throws IOException {
        MediaType contentType = response.getHeaders().getContentType();
        if (isDeclaredBinary(contentType)) {
            drainQuietly(response.getBody());
            return new Preview("[binary response omitted; content-type=" + contentType + "]", true);
        }
        byte[] bytes;
        try (InputStream in = response.getBody()) {
            bytes = in.readNBytes(PREVIEW_READ_BYTES + 1);
        }
        if (bytes.length == 0) {
            return new Preview("", false);
        }
        int usable = Math.min(bytes.length, PREVIEW_READ_BYTES);
        boolean truncated = bytes.length > PREVIEW_READ_BYTES;
        if (contentType == null && looksBinary(bytes, usable)) {
            return new Preview("[binary response omitted]", true);
        }
        String decoded = new String(bytes, 0, usable, StandardCharsets.UTF_8);
        // Masquer AVANT de tronquer pour qu'un secret ne soit jamais coupé en un fragment non masqué.
        String masked = SecretMasker.maskText(decoded);
        if (masked.length() > PREVIEW_MAX_CHARS) {
            masked = masked.substring(0, PREVIEW_MAX_CHARS);
            truncated = true;
        }
        return new Preview(masked, truncated);
    }

    private static boolean isDeclaredBinary(MediaType contentType) {
        if (contentType == null) {
            return false;
        }
        String type = contentType.getType().toLowerCase(Locale.ROOT);
        String subtype = contentType.getSubtype().toLowerCase(Locale.ROOT);
        if (type.equals("text")) {
            return false;
        }
        if (type.equals("application")) {
            return !(subtype.equals("json") || subtype.endsWith("+json") || subtype.equals("xml")
                    || subtype.endsWith("+xml") || subtype.equals("javascript") || subtype.equals("x-www-form-urlencoded")
                    || subtype.equals("graphql") || subtype.equals("hal+json") || subtype.startsWith("problem+"));
        }
        return !(type.equals("image") && subtype.equals("svg+xml"));
    }

    private static boolean looksBinary(byte[] bytes, int length) {
        int limit = Math.min(length, 512);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static void drainQuietly(InputStream in) {
        try (in) {
            in.readNBytes(8192);
        }
        catch (IOException ignored) {
            // L'aperçu est uniquement un bonus : ignorer les erreurs de drainage.
        }
    }
}
