package dev.springlens.oauth2;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.TransportErrors;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.config.SpringLensProperties.OAuth2;
import dev.springlens.security.LocalhostGuard;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * In-memory OAuth2 Authorization Code + PKCE (S256) client for browser login against Keycloak.
 *
 * <p>The flow is lazy: the first protected target call without an explicit {@code Authorization}
 * header starts a loopback callback listener on {@code 127.0.0.1}, opens the authorization URL
 * in the browser, waits for the code callback, exchanges it with the PKCE verifier, and caches
 * the access token (and optional refresh token) in memory. A valid cached token is reused; an
 * expiring token is refreshed with {@code grant_type=refresh_token} before a new browser flow is
 * attempted.</p>
 *
 * <p>Security invariants: redirects are never followed by the shared HTTP client, callback
 * {@code state} and PKCE are always validated, tokens and client secrets are never logged or
 * included in error messages, all HTTP calls use {@link LocalhostGuard}, and stdout is never
 * written to (logs go to stderr).</p>
 */
@Component
public class OAuth2TokenService implements AccessTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(OAuth2TokenService.class);

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long DEFAULT_EXPIRES_IN_SECONDS = 300;
    private static final long MAX_EXPIRES_IN_SECONDS = 365L * 24 * 3600;
    private static final int MAX_TOKEN_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_AUTHORIZATION_CODE_LENGTH = 8192;
    private static final Pattern SAFE_ERROR_CODE = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private static final String TOKEN_HINT =
            "Check SPRINGLENS_OAUTH2_TOKEN_URI, client ID/secret, redirect URI and PKCE support in the "
                    + "authorization server.";
    private static final String AUTHORIZATION_HINT =
            "Check the Keycloak client configuration (authorization endpoint, client ID, scopes and valid redirect URIs) "
                    + "and retry the tool call.";

    private final RestClient restClient;
    private final LocalhostGuard guard;
    private final SpringLensProperties properties;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final BrowserLauncher browserLauncher;
    private final Object lock = new Object();

    private TokenState current;

    /**
     * Creates the OAuth2 token service with the system clock and the default desktop browser launcher.
     *
     * @param restClient shared HTTP client (redirects disabled, bounded timeouts)
     * @param guard local-scope guard applied to authorization and token endpoints
     * @param properties SpringLens configuration including {@code springlens.oauth2.*}
     * @param jsonMapper Jackson mapper used to parse token responses
     */
    @Autowired
    public OAuth2TokenService(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper) {
        this(restClient, guard, properties, jsonMapper, Clock.systemUTC(), new DesktopBrowserLauncher());
    }

    /**
     * Creates the OAuth2 token service with explicit clock and browser launcher (tests).
     *
     * @param restClient shared HTTP client (redirects disabled, bounded timeouts)
     * @param guard local-scope guard applied to authorization and token endpoints
     * @param properties SpringLens configuration including {@code springlens.oauth2.*}
     * @param jsonMapper Jackson mapper used to parse token responses
     * @param clock clock used for token expiry calculations
     * @param browserLauncher browser launcher used to open the authorization URL
     */
    public OAuth2TokenService(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper, Clock clock, BrowserLauncher browserLauncher) {
        this.restClient = restClient;
        this.guard = guard;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.browserLauncher = browserLauncher;
    }

    /**
     * Returns a valid access token, refreshing it or starting the browser flow when necessary.
     *
     * @return a non-blank access token
     * @throws SpringLensException with code {@link ErrorCodes#OAUTH2_CONFIGURATION_ERROR},
     *         {@link ErrorCodes#OAUTH2_AUTHORIZATION_FAILED},
     *         {@link ErrorCodes#OAUTH2_AUTHORIZATION_TIMEOUT} or {@link ErrorCodes#OAUTH2_TOKEN_ERROR}
     */
    @Override
    public String accessToken() {
        OAuth2 oauth2 = properties.getOauth2();
        if (!oauth2.isEnabled()) {
            throw new SpringLensException(ErrorCodes.OAUTH2_CONFIGURATION_ERROR,
                    "OAuth2 authentication is not enabled.", "Set SPRINGLENS_OAUTH2_ENABLED=true to enable it.");
        }
        OAuth2Support.validateConfiguration(oauth2, guard);
        synchronized (lock) {
            if (current != null && clock.instant().isBefore(current.refreshAt())) {
                return current.accessToken();
            }
            if (current != null && !isBlank(current.refreshToken())) {
                try {
                    Map<String, String> form = baseTokenForm(oauth2);
                    form.put("grant_type", "refresh_token");
                    form.put("refresh_token", current.refreshToken());
                    TokenResponse response = requestToken(oauth2, form);
                    String nextRefresh = isBlank(response.refreshToken())
                            ? current.refreshToken()
                            : response.refreshToken();
                    current = toState(response, nextRefresh);
                    log.debug("OAuth2 access token refreshed.");
                    return current.accessToken();
                }
                catch (SpringLensException ex) {
                    log.info("OAuth2 token refresh failed ({}); starting browser authorization.", ex.getCode());
                    current = null;
                }
            }
            TokenResponse response = authorizeInteractive(oauth2);
            current = toState(response, response.refreshToken());
            return current.accessToken();
        }
    }

    private TokenResponse authorizeInteractive(OAuth2 oauth2) {
        URI authorizationEndpoint = OAuth2Support.validateEndpointUri(guard, oauth2.getAuthorizationUri(),
                "SPRINGLENS_OAUTH2_AUTHORIZATION_URI");
        OAuth2Support.validateEndpointUri(guard, oauth2.getTokenUri(), "SPRINGLENS_OAUTH2_TOKEN_URI");
        URI redirectUri = OAuth2Support.validateRedirectUri(oauth2);

        String verifier = randomUrlSafe(32);
        String challenge = base64Url(sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
        String state = randomUrlSafe(24);
        URI authorizationUrl = buildAuthorizationUrl(authorizationEndpoint, oauth2, redirectUri, state, challenge);

        CompletableFuture<String> callback = new CompletableFuture<>();
        CallbackListener listener = startCallbackListener(redirectUri, state, callback);
        try {
            log.info("Opening browser for OAuth2 authorization (redirect URI: {}).", redirectUri);
            try {
                browserLauncher.open(authorizationUrl);
            }
            catch (Exception ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.warn("Could not open the system browser ({}). Open this URL manually: {}",
                        ex.getClass().getSimpleName(), authorizationUrl);
                throw new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                        "Could not open the system browser for OAuth2 authentication.",
                        "Open the authorization URL logged on SpringLens stderr in a browser, or configure a working "
                                + "browser, then retry the tool call.",
                        ex);
            }
            String code;
            try {
                code = callback.get(timeoutMillis(oauth2.getAuthorizationTimeout()), TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException ex) {
                throw new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_TIMEOUT,
                        "OAuth2 browser authorization was not completed within "
                                + formatDuration(oauth2.getAuthorizationTimeout()) + ".",
                        "Retry the tool call and complete the login in the browser; increase "
                                + "SPRINGLENS_OAUTH2_AUTHORIZATION_TIMEOUT if needed.");
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                        "OAuth2 browser authorization was interrupted.", "Retry the tool call.");
            }
            catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof SpringLensException sle) {
                    throw sle;
                }
                throw new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                        "OAuth2 browser authorization failed.", AUTHORIZATION_HINT, cause);
            }
            Map<String, String> form = baseTokenForm(oauth2);
            form.put("grant_type", "authorization_code");
            form.put("code", code);
            form.put("redirect_uri", redirectUri.toString());
            form.put("code_verifier", verifier);
            TokenResponse response = requestToken(oauth2, form);
            log.debug("OAuth2 browser authorization completed.");
            return response;
        }
        finally {
            listener.close();
        }
    }

    private TokenResponse requestToken(OAuth2 oauth2, Map<String, String> form) {
        URI tokenUri = OAuth2Support.validateEndpointUri(guard, oauth2.getTokenUri(),
                "SPRINGLENS_OAUTH2_TOKEN_URI");
        String encodedForm = encodeForm(form);
        RawResponse response;
        try {
            response = restClient.post()
                    .uri(tokenUri)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(encodedForm)
                    .exchange((request, clientResponse) -> {
                        InputStream body = clientResponse.getBody();
                        byte[] bytes = body == null ? new byte[0]
                                : body.readNBytes(MAX_TOKEN_RESPONSE_BYTES + 1);
                        if (bytes.length > MAX_TOKEN_RESPONSE_BYTES) {
                            throw new SpringLensException(ErrorCodes.OAUTH2_TOKEN_ERROR,
                                    "OAuth2 token endpoint response exceeds " + MAX_TOKEN_RESPONSE_BYTES + " bytes.",
                                    TOKEN_HINT);
                        }
                        return new RawResponse(clientResponse.getStatusCode().value(),
                                new String(bytes, StandardCharsets.UTF_8));
                    });
        }
        catch (SpringLensException ex) {
            throw ex;
        }
        catch (RestClientException ex) {
            String reason = TransportErrors.describe(ex);
            throw new SpringLensException(ErrorCodes.OAUTH2_TOKEN_ERROR,
                    "Cannot reach the OAuth2 token endpoint (" + reason + ").", TOKEN_HINT, ex);
        }
        if (response == null) {
            throw new SpringLensException(ErrorCodes.OAUTH2_TOKEN_ERROR,
                    "OAuth2 token endpoint returned an empty response.", TOKEN_HINT);
        }
        return parseTokenResponse(response.status(), response.body());
    }

    private TokenResponse parseTokenResponse(int status, String body) {
        JsonNode root = null;
        String parseError = null;
        if (!isBlank(body)) {
            try {
                root = jsonMapper.readTree(body);
            }
            catch (JacksonException ex) {
                parseError = "invalid JSON";
            }
        }
        if (status < 200 || status >= 300) {
            String errorCode = root == null || !root.isObject() ? null : sanitizeErrorCode(text(root.get("error")));
            String suffix = errorCode == null ? "" : " (" + errorCode + ")";
            throw new SpringLensException(ErrorCodes.OAUTH2_TOKEN_ERROR,
                    "OAuth2 token endpoint returned HTTP " + status + suffix + ".", TOKEN_HINT);
        }
        if (parseError != null || root == null || !root.isObject()) {
            throw new SpringLensException(ErrorCodes.OAUTH2_TOKEN_ERROR,
                    "OAuth2 token endpoint returned an invalid JSON response.", TOKEN_HINT);
        }
        String accessToken = text(root.get("access_token"));
        if (isBlank(accessToken) || OAuth2Support.containsControl(accessToken)) {
            throw new SpringLensException(ErrorCodes.OAUTH2_TOKEN_ERROR,
                    "OAuth2 token endpoint response did not contain a valid access_token.", TOKEN_HINT);
        }
        String refreshToken = text(root.get("refresh_token"));
        if (isBlank(refreshToken) || OAuth2Support.containsControl(refreshToken)) {
            refreshToken = null;
        }
        long expiresIn = parseExpiresIn(root.get("expires_in"));
        return new TokenResponse(accessToken, refreshToken, expiresIn);
    }

    private TokenState toState(TokenResponse response, String refreshToken) {
        long expiresIn = response.expiresInSeconds();
        long skew = Math.min(30L, expiresIn / 10L);
        long usableSeconds = Math.max(1L, expiresIn - skew);
        Instant refreshAt = clock.instant().plusSeconds(usableSeconds);
        return new TokenState(response.accessToken(), refreshAt, refreshToken);
    }

    private static long parseExpiresIn(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return DEFAULT_EXPIRES_IN_SECONDS;
        }
        long seconds = -1;
        if (node.isNumber()) {
            seconds = node.longValue();
        }
        else if (node.isString()) {
            try {
                seconds = Long.parseLong(node.stringValue().trim());
            }
            catch (NumberFormatException ex) {
                seconds = -1;
            }
        }
        if (seconds <= 0 || seconds > MAX_EXPIRES_IN_SECONDS) {
            return DEFAULT_EXPIRES_IN_SECONDS;
        }
        return seconds;
    }

    private static Map<String, String> baseTokenForm(OAuth2 oauth2) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", oauth2.getClientId().trim());
        if (oauth2.hasClientSecret()) {
            form.put("client_secret", oauth2.getClientSecret());
        }
        return form;
    }

    private URI buildAuthorizationUrl(URI endpoint, OAuth2 oauth2, URI redirectUri, String state, String challenge) {
        StringBuilder url = new StringBuilder(endpoint.toString());
        url.append(endpoint.getRawQuery() == null ? '?' : '&');
        appendQueryParam(url, "response_type", "code");
        appendQueryParam(url, "client_id", oauth2.getClientId().trim());
        appendQueryParam(url, "redirect_uri", redirectUri.toString());
        if (!isBlank(oauth2.getScopes())) {
            appendQueryParam(url, "scope", oauth2.getScopes().trim());
        }
        appendQueryParam(url, "state", state);
        appendQueryParam(url, "code_challenge", challenge);
        appendQueryParam(url, "code_challenge_method", "S256");
        try {
            return new URI(url.toString());
        }
        catch (java.net.URISyntaxException ex) {
            throw new SpringLensException(ErrorCodes.OAUTH2_CONFIGURATION_ERROR,
                    "The OAuth2 authorization URL could not be constructed.", AUTHORIZATION_HINT, ex);
        }
    }

    private CallbackListener startCallbackListener(URI redirectUri, String expectedState,
            CompletableFuture<String> callback) {
        int port = redirectUri.getPort();
        String path = redirectUri.getPath();
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        }
        catch (IOException | RuntimeException ex) {
            throw new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                    "Cannot start the OAuth2 callback listener on 127.0.0.1:" + port + ".",
                    "Choose a free loopback port in SPRINGLENS_OAUTH2_REDIRECT_URI and register that exact URI in "
                            + "the authorization server; then retry.",
                    ex);
        }
        AtomicBoolean handled = new AtomicBoolean(false);
        server.createContext(path, exchange -> handleCallback(exchange, path, expectedState, callback, handled));
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "springlens-oauth2-callback");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.start();
        return new CallbackListener(server, executor);
    }

    private static void handleCallback(HttpExchange exchange, String expectedPath, String expectedState,
            CompletableFuture<String> callback, AtomicBoolean handled) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (!expectedPath.equals(path)) {
                respondHtml(exchange, 404, page("Not found",
                        "This is not the SpringLens OAuth2 callback endpoint."));
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().add("Allow", "GET");
                respondHtml(exchange, 405, page("Method not allowed",
                        "The SpringLens OAuth2 callback only accepts GET requests."));
                return;
            }
            if (!handled.compareAndSet(false, true)) {
                respondHtml(exchange, 400, page("Authentication already handled",
                        "This authentication callback was already processed."));
                return;
            }
            Map<String, String> params;
            try {
                params = parseQuery(exchange.getRequestURI().getRawQuery());
            }
            catch (IllegalArgumentException ex) {
                respondHtml(exchange, 400, page("Authentication failed", "Invalid callback parameters."));
                callback.completeExceptionally(new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                        "OAuth2 callback query string could not be decoded.", AUTHORIZATION_HINT));
                return;
            }
            String receivedState = params.get("state");
            if (!constantTimeEquals(expectedState, receivedState)) {
                respondHtml(exchange, 400, page("Authentication failed",
                        "The authorization response state was invalid."));
                callback.completeExceptionally(new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                        "OAuth2 callback state mismatch; the authorization response was rejected.",
                        AUTHORIZATION_HINT));
                return;
            }
            String error = params.get("error");
            if (error != null) {
                String errorCode = sanitizeErrorCode(error);
                String suffix = errorCode == null ? "" : " '" + errorCode + "'";
                respondHtml(exchange, 400, page("Authentication failed",
                        "The authorization server rejected the login. You can close this window."));
                callback.completeExceptionally(new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                        "Authorization server returned OAuth2 error" + suffix + ".", AUTHORIZATION_HINT));
                return;
            }
            String code = params.get("code");
            if (isBlank(code) || code.length() > MAX_AUTHORIZATION_CODE_LENGTH
                    || OAuth2Support.containsControl(code)) {
                respondHtml(exchange, 400, page("Authentication failed",
                        "The authorization code was missing or invalid."));
                callback.completeExceptionally(new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                        "OAuth2 callback did not contain a valid authorization code.", AUTHORIZATION_HINT));
                return;
            }
            try {
                respondHtml(exchange, 200, page("Authentication complete",
                        "Authentication succeeded. You can close this window and return to your MCP client."));
            }
            finally {
                callback.complete(code);
            }
        }
        catch (IOException ex) {
            completeCallbackFailure(callback, ex);
            throw ex;
        }
        catch (RuntimeException ex) {
            completeCallbackFailure(callback, ex);
            throw ex;
        }
    }

    private static void completeCallbackFailure(CompletableFuture<String> callback, Exception cause) {
        if (!callback.isDone()) {
            callback.completeExceptionally(new SpringLensException(ErrorCodes.OAUTH2_AUTHORIZATION_FAILED,
                    "OAuth2 callback handling failed.", AUTHORIZATION_HINT, cause));
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int index = pair.indexOf('=');
            String name = URLDecoder.decode(index < 0 ? pair : pair.substring(0, index), StandardCharsets.UTF_8);
            String value = index < 0 ? ""
                    : URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8);
            params.putIfAbsent(name, value);
        }
        return params;
    }

    private static void respondHtml(HttpExchange exchange, int status, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
        finally {
            exchange.close();
        }
    }

    private static String page(String title, String message) {
        return "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>" + title
                + "</title></head><body><h1>" + title + "</h1><p>" + message + "</p></body></html>";
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static void appendQueryParam(StringBuilder url, String name, String value) {
        if (url.charAt(url.length() - 1) != '?' && url.charAt(url.length() - 1) != '&') {
            url.append('&');
        }
        url.append(URLEncoder.encode(name, StandardCharsets.UTF_8));
        url.append('=');
        url.append(URLEncoder.encode(value, StandardCharsets.UTF_8));
    }

    private static String encodeForm(Map<String, String> form) {
        StringBuilder encoded = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (encoded.length() > 0) {
                encoded.append('&');
            }
            encoded.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
            encoded.append('=');
            encoded.append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return encoded.toString();
    }

    private static String sanitizeErrorCode(String value) {
        if (isBlank(value)) {
            return null;
        }
        String trimmed = value.trim();
        return SAFE_ERROR_CODE.matcher(trimmed).matches() ? trimmed : null;
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isString()) {
            return node.stringValue();
        }
        if (node.isNumber() || node.isBoolean()) {
            return node.asString();
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static long timeoutMillis(Duration timeout) {
        return Math.max(1L, timeout.toMillis());
    }

    private static String formatDuration(Duration duration) {
        if (duration.toMillis() % 1000 == 0) {
            return duration.toSeconds() + "s";
        }
        return duration.toMillis() + " ms";
    }

    private static String randomUrlSafe(int byteCount) {
        byte[] bytes = new byte[byteCount];
        RANDOM.nextBytes(bytes);
        return base64Url(bytes);
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private record RawResponse(int status, String body) {
    }

    private record TokenResponse(String accessToken, String refreshToken, long expiresInSeconds) {
    }

    private record TokenState(String accessToken, Instant refreshAt, String refreshToken) {
    }

    private record CallbackListener(HttpServer server, ExecutorService executor) {

        void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
