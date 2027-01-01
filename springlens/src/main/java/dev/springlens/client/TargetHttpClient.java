package dev.springlens.client;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import tools.jackson.databind.json.JsonMapper;

/**
 * Client HTTP contrôlé vers l'application cible.
 *
 * <p>Seules les méthodes {@code GET}, {@code HEAD}, {@code OPTIONS} et {@code POST} (choisie
 * explicitement par l'appelant) sont autorisées ; un corps n'est accepté qu'avec {@code POST}.
 * Chaque URI finale est revalidée par {@link LocalhostGuard} juste avant l'appel. Les redirections
 * ne sont jamais suivies et les headers de réponse ne sont jamais renvoyés ni journalisés. Le
 * corps de réponse est résumé par un aperçu masqué et limité à {@value #PREVIEW_MAX_CHARS}
 * caractères (voir {@link ResponsePreviewReader}).</p>
 *
 * <p>La validation complète ({@link #prepare}) est séparée de l'exécution ({@link #execute}) afin
 * que les appelants puissent échouer avant tout effet de bord (verrou, snapshot de log,
 * modification de niveau de log).</p>
 */
@Component
public class TargetHttpClient {

    private static final Logger log = LoggerFactory.getLogger(TargetHttpClient.class);

    /** Méthodes HTTP acceptées vers l'application cible. */
    public static final Set<String> ALLOWED_METHODS = Set.of("GET", "HEAD", "OPTIONS", "POST");

    /** Taille maximale du corps de requête, en octets UTF-8. */
    public static final int MAX_BODY_BYTES = 64 * 1024;

    /** Nombre maximal de headers de requête. @see HeadersParser#MAX_HEADERS */
    public static final int MAX_HEADERS = HeadersParser.MAX_HEADERS;

    /** Maximum length of a header value. @see HeadersParser#MAX_HEADER_VALUE_LENGTH */
    public static final int MAX_HEADER_VALUE_LENGTH = HeadersParser.MAX_HEADER_VALUE_LENGTH;

    /** Maximum length of headers JSON. @see HeadersParser#MAX_HEADERS_JSON_LENGTH */
    public static final int MAX_HEADERS_JSON_LENGTH = HeadersParser.MAX_HEADERS_JSON_LENGTH;

    /** Maximum length of response preview. @see ResponsePreviewReader#PREVIEW_MAX_CHARS */
    public static final int PREVIEW_MAX_CHARS = ResponsePreviewReader.PREVIEW_MAX_CHARS;

    private final RestClient restClient;
    private final LocalhostGuard guard;
    private final SpringLensProperties properties;
    private final JsonMapper jsonMapper;

    /**
     * Creates the target HTTP client.
     *
     * @param restClient {@code RestClient} configured without redirects and with timeouts
     * @param guard local scope guard applied to every URL
     * @param properties SpringLens configuration (target base URL)
     * @param jsonMapper mapper used to parse {@code headersJson}
     */
    public TargetHttpClient(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper) {
        this.restClient = restClient;
        this.guard = guard;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Fully validated request, ready to execute.
     *
     * <p>{@link #toString()} never exposes header values: callers must not log a
     * {@code PreparedRequest} any other way.</p>
     *
     * @param method HTTP method normalized to uppercase
     * @param uri final validated URI (localhost allowed, no fragment)
     * @param headers validated request headers (immutable)
     * @param body request body, or {@code null} (allowed only with {@code POST})
     */
    public record PreparedRequest(String method, URI uri, Map<String, String> headers, String body) {
        @Override
        public String toString() {
            return "PreparedRequest[method=" + method + ", uri=" + uri + ", headerCount=" + headers.size() + "]";
        }
    }

    /**
     * Validates method, path, headers and body without making any network call.
     *
     * <p>Use to fail before acquiring a lock, taking a log snapshot, or modifying a
     * log level.</p>
     *
     * @param method HTTP method ({@code GET}, {@code HEAD}, {@code OPTIONS} or {@code POST})
     * @param path relative path starting with single {@code /}, with optional query string
     * @param headersJson optional headers JSON object
     * @param body optional body, only with {@code POST}
     * @return validated request ready for {@link #execute(PreparedRequest)}
     * @throws SpringLensException codes {@link ErrorCodes#INVALID_HTTP_METHOD},
     *         {@link ErrorCodes#METHOD_NOT_ALLOWED}, {@link ErrorCodes#INVALID_PATH},
     *         {@link ErrorCodes#INVALID_HEADERS}, {@link ErrorCodes#TOO_MANY_HEADERS},
     *         {@link ErrorCodes#BODY_NOT_ALLOWED}, {@link ErrorCodes#BODY_TOO_LARGE},
     *         {@link ErrorCodes#INVALID_URL} or {@link ErrorCodes#NON_LOCALHOST_BLOCKED}
     */
    public PreparedRequest prepare(String method, String path, String headersJson, String body) {
        String normalizedMethod = validateMethod(method);
        Map<String, String> headers = HeadersParser.parse(headersJson, jsonMapper);
        String effectiveBody = validateBody(normalizedMethod, body);
        validatePath(path);

        String base = properties.normalizedTargetBaseUrl();
        guard.validateHttpUri(base, "SPRINGLENS_TARGET_BASE_URL");
        // Simple concatenation (never URI.resolve): a path cannot replace the validated base URL.
        URI finalUri = guard.validateHttpUri(base + path, "Request URL");
        return new PreparedRequest(normalizedMethod, finalUri, Map.copyOf(headers), effectiveBody);
    }

    /**
     * Valide puis exécute un appel HTTP vers l'application cible.
     *
     * @param method méthode HTTP autorisée
     * @param path chemin relatif
     * @param headersJson headers JSON optionnels
     * @param body corps optionnel (POST uniquement)
     * @return le résultat HTTP (statut, durée, aperçu, éventuelle erreur de transport)
     * @throws SpringLensException en cas d'entrée invalide (voir {@link #prepare})
     */
    public HttpCallResult call(String method, String path, String headersJson, String body) {
        return execute(prepare(method, path, headersJson, body));
    }

    /**
     * Exécute une requête préparée. Les erreurs de transport et les rejets du client HTTP
     * ({@link IllegalArgumentException} pour un header restreint) sont convertis en
     * {@link HttpCallResult} avec {@code statusCode == null} et un message dans
     * {@code transportError} ; les statuts HTTP 4xx/5xx sont retournés normalement.
     *
     * @param request requête issue de {@link #prepare}
     * @return le résultat de l'appel, jamais {@code null}
     */
    public HttpCallResult execute(PreparedRequest request) {
        long start = System.nanoTime();
        try {
            HttpMethod httpMethod = HttpMethod.valueOf(request.method());
            RestClient.RequestBodySpec spec = restClient.method(httpMethod).uri(request.uri());
            if (!request.headers().isEmpty()) {
                spec.headers(httpHeaders -> request.headers().forEach(httpHeaders::add));
            }
            if (request.method().equals("POST") && request.body() != null && !request.body().isEmpty()) {
                if (!containsHeaderIgnoreCase(request.headers(), "Content-Type")) {
                    spec.contentType(MediaType.APPLICATION_JSON);
                }
                spec.body(request.body());
            }
            HttpCallResult result = spec.exchange((httpRequest, response) -> {
                int status = response.getStatusCode().value();
                ResponsePreviewReader.Preview preview = ResponsePreviewReader.read(response);
                long elapsed = Math.max(0, (System.nanoTime() - start) / 1_000_000);
                return new HttpCallResult(status, elapsed, preview.text(), preview.truncated(), null);
            });
            if (result == null) {
                long elapsed = Math.max(0, (System.nanoTime() - start) / 1_000_000);
                return new HttpCallResult(null, elapsed, null, false, "Empty response from HTTP client");
            }
            return result;
        }
        catch (RestClientException ex) {
            long elapsed = Math.max(0, (System.nanoTime() - start) / 1_000_000);
            String reason = TransportErrors.describe(ex);
            log.debug("Target call {} {} failed at transport level: {}", request.method(), request.uri().getPath(), reason);
            return new HttpCallResult(null, elapsed, null, false, reason);
        }
        catch (IllegalArgumentException ex) {
            // Levée par java.net.http.HttpClient pour un header restreint ou une valeur invalide.
            long elapsed = Math.max(0, (System.nanoTime() - start) / 1_000_000);
            return new HttpCallResult(null, elapsed, null, false, "Request rejected by HTTP client (restricted header or invalid value)");
        }
    }

    private static boolean containsHeaderIgnoreCase(Map<String, String> headers, String name) {
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static void validatePath(String path) {
        if (path == null || path.isEmpty()) {
            throw new SpringLensException(ErrorCodes.INVALID_PATH, "Path must not be empty.",
                    "Use a path starting with '/', e.g. /api/orders.");
        }
        if (!path.startsWith("/") || path.startsWith("//")) {
            throw new SpringLensException(ErrorCodes.INVALID_PATH,
                    "Path must be a relative path starting with a single '/'.",
                    "Use a path starting with '/', e.g. /api/orders. Absolute URLs are not accepted.");
        }
        for (int i = 0; i < path.length(); i++) {
            char ch = path.charAt(i);
            if (ch == '\r' || ch == '\n' || ch < 0x20 || ch == 0x7f) {
                throw new SpringLensException(ErrorCodes.INVALID_PATH, "Path contains control characters.");
            }
        }
        if (path.indexOf('\\') >= 0) {
            throw new SpringLensException(ErrorCodes.INVALID_PATH, "Path must not contain backslashes.");
        }
    }

    private static String validateMethod(String method) {
        if (method == null || method.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_HTTP_METHOD, "HTTP method is required.",
                    "Use GET, HEAD, OPTIONS, or POST.");
        }
        String normalized = method.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(normalized)) {
            throw new SpringLensException(ErrorCodes.METHOD_NOT_ALLOWED,
                    "HTTP method '" + normalized + "' is not allowed; only GET, HEAD, OPTIONS and POST are accepted.",
                    "SpringLens never sends PUT, PATCH, DELETE, TRACE or CONNECT to the target.");
        }
        return normalized;
    }

    private static String validateBody(String method, String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        if (!method.equals("POST")) {
            throw new SpringLensException(ErrorCodes.BODY_NOT_ALLOWED, "A request body is only allowed with POST.",
                    "Remove the body, or use POST explicitly.");
        }
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            throw new SpringLensException(ErrorCodes.BODY_TOO_LARGE,
                    "Request body exceeds " + MAX_BODY_BYTES + " bytes.");
        }
        return body;
    }
}
