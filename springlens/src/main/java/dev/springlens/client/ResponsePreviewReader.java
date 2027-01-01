package dev.springlens.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;

import dev.springlens.security.SecretMasker;

/**
 * Extracts a bounded and masked text preview from an HTTP response body.
 *
 * <p>Rules:</p>
 * <ul>
 *   <li>a binary content-type (or a body without content-type containing a null byte) is
 *       never returned: only a marker {@code [binary response omitted]} is produced;</li>
 *   <li>at most {@value #PREVIEW_READ_BYTES} bytes are read and decoded as UTF-8;</li>
 *   <li>the text is <strong>masked before being truncated</strong> to {@value #PREVIEW_MAX_CHARS}
 *       characters, so a secret is never cut into an unmasked fragment.</li>
 * </ul>
 */
public final class ResponsePreviewReader {

    /** Maximum length of the returned text preview. */
    public static final int PREVIEW_MAX_CHARS = 1024;

    private static final int PREVIEW_READ_BYTES = 4096;

    private ResponsePreviewReader() {
    }

    /**
     * Bounded preview of a response body.
     *
     * @param text masked and truncated text (never {@code null}, possibly empty)
     * @param truncated {@code true} if the body was binary, larger than the read limit,
     *        or if the masked text was truncated
     */
    public record Preview(String text, boolean truncated) {
    }

    /**
     * Reads the preview of an HTTP response. The response stream is consumed (or drained for
     * binary content) and closed.
     *
     * @param response HTTP response in exchange
     * @return the masked text preview and its truncation indicator
     * @throws IOException if reading the body fails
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
        // Mask BEFORE truncating so a secret is never cut into an unmasked fragment.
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
            // The preview is only a bonus: ignore drain errors.
        }
    }
}
