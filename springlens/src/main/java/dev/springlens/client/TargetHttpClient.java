package dev.springlens.client;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.oauth2.AccessTokenProvider;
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
    private final AccessTokenProvider tokenProvider;

    /**
     * Creates the target HTTP client without OAuth2 token injection.
     *
     * @param restClient {@code RestClient} configured without redirects and with timeouts
     * @param guard local scope guard applied to every URL
     * @param properties SpringLens configuration (target base URL)
     * @param jsonMapper mapper used to parse {@code headersJson}
     */
    public TargetHttpClient(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper) {
        this(restClient, guard, properties, jsonMapper, null);
    }

    /**
     * Creates the target HTTP client with optional OAuth2 bearer token injection.
     *
     * @param restClient {@code RestClient} configured without redirects and with timeouts
     * @param guard local scope guard applied to every URL
     * @param properties SpringLens configuration (target base URL and OAuth2 settings)
     * @param jsonMapper mapper used to parse {@code headersJson}
     * @param tokenProvider optional OAuth2 token provider; {@code null} disables injection
     */
    @Autowired
    public TargetHttpClient(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper, AccessTokenProvider tokenProvider) {
        this.restClient = restClient;
        this.guard = guard;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.tokenProvider = tokenProvider;
    }

    /**
     * Fully validated request, ready to execute.
     *
     * <p>{@link #toString()} never exposes header values or an OAuth2 bearer token: callers must not
     * log a {@code PreparedRequest} any other way. The bearer token acquired by
     * {@link #prepareAuthorization(PreparedRequest)} is kept only in memory for this request so
     * that execution does not call the token provider while a trace lock is held.</p>
     */
    public static final class PreparedRequest {

        private final String method;
        private final URI uri;
        private final Map<String, String> headers;
        private final String body;
        private volatile String bearerToken;

        /**
         * Creates a validated request without a pre-acquired bearer token.
         *
         * @param method HTTP method normalized to uppercase
         * @param uri final validated URI (localhost allowed, no fragment)
         * @param headers validated request headers (immutable)
         * @param body request body, or {@code null} (allowed only with {@code POST})
         */
        public PreparedRequest(String method, URI uri, Map<String, String> headers, String body) {
            this.method = method;
            this.uri = uri;
            this.headers = headers;
            this.body = body;
        }

        /**
         * Returns the HTTP method normalized to uppercase.
         *
         * @return the HTTP method
         */
        public String method() {
            return method;
        }

        /**
         * Returns the final validated request URI.
         *
         * @return the validated URI
         */
        public URI uri() {
            return uri;
        }

        /**
         * Returns the validated request headers.
         *
         * @return immutable request headers
         */
        public Map<String, String> headers() {
            return headers;
        }

        /**
         * Returns the request body.
         *
         * @return the body, or {@code null}
         */
        public String body() {
            return body;
        }

        private void bindBearerToken(String token) {
            this.bearerToken = token;
        }

        private String boundBearerToken() {
            return bearerToken;
        }

        @Override
        public String toString() {
            return "PreparedRequest[method=" + method + ", uri=" + uri + ", headerCount=" + headers.size() + "]";
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof PreparedRequest that)) {
                return false;
            }
            return Objects.equals(method, that.method)
                    && Objects.equals(uri, that.uri)
                    && Objects.equals(headers, that.headers)
                    && Objects.equals(body, that.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(method, uri, headers, body);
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
     * Ensures an OAuth2 access token is ready before the caller takes a trace lock, snapshots a
     * log file or changes a logger level, and stores it on the prepared request.
     *
     * <p>This method is a no-op when OAuth2 is disabled or when the request already carries an
     * explicit {@code Authorization} header. Otherwise it may block while the browser login or
     * token refresh runs. The resulting token is reused by {@link #execute(PreparedRequest)} so no
     * provider call happens while a trace lock is held.</p>
     *
     * @param request validated request from {@link #prepare}
     * @throws SpringLensException with an {@code OAUTH2_*} code if authentication fails
     */
    public void prepareAuthorization(PreparedRequest request) {
        if (needsBearerToken(request)) {
            request.bindBearerToken(resolveBearerToken());
        }
    }

    /**
     * Exécute une requête préparée. Les erreurs de transport et les rejets du client HTTP
     * ({@link IllegalArgumentException} pour un header restreint) sont convertis en
     * {@link HttpCallResult} avec {@code statusCode == null} et un message dans
     * {@code transportError} ; les statuts HTTP 4xx/5xx sont retournés normalement.
     *
     * <p>When OAuth2 is enabled and the request has no explicit {@code Authorization} header, the
     * bearer token acquired by {@link #prepareAuthorization(PreparedRequest)} is reused. If
     * {@code prepareAuthorization} was not called (for example with
     * {@link #call(String, String, String, String)}), the token is resolved at execution time.
     * Explicit headers always take precedence, and a 401 response is returned as-is without
     * retrying the request.</p>
     *
     * @param request requête issue de {@link #prepare}
     * @return le résultat de l'appel, jamais {@code null}
     */
    public HttpCallResult execute(PreparedRequest request) {
        long start = System.nanoTime();
        try {
            String resolvedToken = null;
            if (needsBearerToken(request)) {
                String prepared = request.boundBearerToken();
                resolvedToken = prepared != null ? validateToken(prepared) : resolveBearerToken();
            }
            String bearerToken = resolvedToken;
            HttpMethod httpMethod = HttpMethod.valueOf(request.method());
            RestClient.RequestBodySpec spec = restClient.method(httpMethod).uri(request.uri());
            if (!request.headers().isEmpty() || bearerToken != null) {
                spec.headers(httpHeaders -> {
                    request.headers().forEach(httpHeaders::add);
                    if (bearerToken != null) {
                        httpHeaders.set("Authorization", "Bearer " + bearerToken);
                    }
                });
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

    private boolean needsBearerToken(PreparedRequest request) {
        if (!properties.getOauth2().isEnabled() || containsHeaderIgnoreCase(request.headers(), "Authorization")) {
            return false;
        }
        if (tokenProvider == null) {
            throw new SpringLensException(ErrorCodes.OAUTH2_CONFIGURATION_ERROR,
                    "OAuth2 is enabled but no access token provider is configured.",
                    "Restart SpringLens with the OAuth2 Spring beans enabled or disable SPRINGLENS_OAUTH2_ENABLED.");
        }
        return true;
    }

    private String resolveBearerToken() {
        return validateToken(tokenProvider.accessToken());
    }

    private static String validateToken(String token) {
        if (token == null || token.isBlank() || containsControlCharacter(token)) {
            throw new SpringLensException(ErrorCodes.OAUTH2_TOKEN_ERROR,
                    "The OAuth2 provider returned an empty or invalid access token.",
                    "Retry authentication or check the OAuth2 configuration.");
        }
        return token;
    }

    private static boolean containsControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                return true;
            }
        }
        return false;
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
