package dev.springlens.oauth2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.springlens.SpringLensException;
import dev.springlens.client.HttpCallResult;
import dev.springlens.client.TargetHttpClient;
import dev.springlens.client.TargetHttpClient.PreparedRequest;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.TraceCoordinator;
import tools.jackson.databind.json.JsonMapper;

class OAuth2TokenServiceTest {

    private HttpServer idp;
    private SpringLensProperties properties;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final MutableClock clock = new MutableClock(Instant.parse("2027-01-01T12:00:00Z"));
    private final HttpClient callbackHttp = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final AtomicInteger redirectHits = new AtomicInteger();
    private final AtomicReference<Function<Map<String, String>, TokenReply>> tokenResponder =
            new AtomicReference<>();
    private final AtomicReference<String> lastTokenContentType = new AtomicReference<>();
    private final List<Map<String, String>> tokenForms = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<Map<String, String>> capturedAuthorizationParams = new AtomicReference<>();
    private final List<URI> authorizationUris = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<Integer> callbackStatus = new AtomicReference<>();
    private final AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
    private final AtomicReference<Throwable> tokenHandlerFailure = new AtomicReference<>();
    private final AtomicReference<String> targetAuthorization = new AtomicReference<>();
    private final CountDownLatch callbackServed = new CountDownLatch(1);

    @BeforeEach
    void setUp() throws IOException {
        idp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        idp.createContext("/token", this::handleToken);
        idp.createContext("/target", exchange -> {
            targetAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
            exchange.close();
        });
        idp.createContext("/redirect", exchange -> {
            redirectHits.incrementAndGet();
            exchange.getResponseHeaders().set("Location", baseUrl() + "/token");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        idp.start();

        properties = new SpringLensProperties();
        SpringLensProperties.OAuth2 oauth2 = properties.getOauth2();
        oauth2.setEnabled(true);
        oauth2.setAuthorizationUri(baseUrl() + "/auth");
        oauth2.setTokenUri(baseUrl() + "/token");
        oauth2.setClientId("springlens-cli");
        oauth2.setScopes("openid orders.read");
        oauth2.setRedirectUri("http://127.0.0.1:" + freePort() + "/callback");
        oauth2.setAuthorizationTimeout(Duration.ofSeconds(5));
        tokenResponder.set(form -> TokenReply.ok("{\"access_token\":\"access-1\",\"token_type\":\"Bearer\","
                + "\"expires_in\":3600,\"refresh_token\":\"refresh-1\"}"));
    }

    @AfterEach
    void tearDown() {
        idp.stop(0);
    }

    @Test
    void performsPkceBrowserFlowAndCachesToken() throws Exception {
        properties.getOauth2().setClientSecret("client-secret-value");
        OAuth2TokenService service = service(browserWithDefaultCallback());

        String first = service.accessToken();
        String second = service.accessToken();

        assertThat(first).isEqualTo("access-1");
        assertThat(second).isEqualTo("access-1");
        assertThat(tokenRequests).hasValue(1);
        assertThat(authorizationUris).hasSize(1);
        assertThat(tokenHandlerFailure.get()).isNull();

        Map<String, String> auth = capturedAuthorizationParams.get();
        assertThat(auth).containsEntry("response_type", "code")
                .containsEntry("client_id", "springlens-cli")
                .containsEntry("scope", "openid orders.read")
                .containsEntry("redirect_uri", properties.getOauth2().getRedirectUri())
                .containsEntry("code_challenge_method", "S256");
        assertThat(auth.get("state")).isNotBlank();
        assertThat(auth.get("code_challenge")).isNotBlank();
        assertThat(authorizationUris.get(0).toString())
                .doesNotContain("code_verifier")
                .doesNotContain("access-1");

        Map<String, String> form = tokenForms.get(0);
        assertThat(form).containsEntry("grant_type", "authorization_code")
                .containsEntry("code", "auth-code-123")
                .containsEntry("redirect_uri", properties.getOauth2().getRedirectUri())
                .containsEntry("client_id", "springlens-cli")
                .containsEntry("client_secret", "client-secret-value");
        assertThat(lastTokenContentType.get()).startsWith("application/x-www-form-urlencoded");
        assertThat(s256(form.get("code_verifier"))).isEqualTo(auth.get("code_challenge"));

        assertThat(callbackServed.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(callbackFailure.get()).isNull();
        assertThat(callbackStatus.get()).isEqualTo(200);
        // The loopback callback listener must be closed after the flow.
        assertPortReusable(properties.getOauth2().getRedirectUri());
    }

    @Test
    void publicClientOmitsClientSecretFromTokenRequest() {
        OAuth2TokenService service = service(browserWithDefaultCallback());

        assertThat(service.accessToken()).isEqualTo("access-1");

        assertThat(tokenForms.get(0)).doesNotContainKey("client_secret");
        assertThat(tokenForms.get(0).get("code_verifier")).isNotBlank();
    }

    @Test
    void refreshesExpiredTokenWithoutOpeningBrowserAgain() {
        tokenResponder.set(form -> {
            if ("refresh_token".equals(form.get("grant_type"))) {
                return form.get("refresh_token").equals("refresh-2")
                        ? TokenReply.ok("{\"access_token\":\"access-3\",\"expires_in\":1}")
                        : TokenReply.ok("{\"access_token\":\"access-2\",\"expires_in\":1,"
                                + "\"refresh_token\":\"refresh-2\"}");
            }
            return TokenReply.ok("{\"access_token\":\"access-1\",\"expires_in\":1,\"refresh_token\":\"refresh-1\"}");
        });
        OAuth2TokenService service = service(browserWithDefaultCallback());

        assertThat(service.accessToken()).isEqualTo("access-1");
        clock.advance(Duration.ofSeconds(2));
        assertThat(service.accessToken()).isEqualTo("access-2");
        clock.advance(Duration.ofSeconds(2));
        assertThat(service.accessToken()).isEqualTo("access-3");

        assertThat(authorizationUris).hasSize(1);
        assertThat(tokenForms).hasSize(3);
        assertThat(tokenForms.get(1)).containsEntry("grant_type", "refresh_token")
                .containsEntry("refresh_token", "refresh-1")
                .containsEntry("client_id", "springlens-cli")
                .doesNotContainKey("code_verifier");
        assertThat(tokenForms.get(2)).containsEntry("refresh_token", "refresh-2");
    }

    @Test
    void fallsBackToBrowserFlowWhenRefreshFails() {
        tokenResponder.set(form -> {
            if ("refresh_token".equals(form.get("grant_type"))) {
                return TokenReply.error(400, "{\"error\":\"invalid_grant\"}");
            }
            long codeRequests = tokenForms.stream()
                    .filter(f -> "authorization_code".equals(f.get("grant_type")))
                    .count();
            return codeRequests >= 2
                    ? TokenReply.ok("{\"access_token\":\"access-2\",\"expires_in\":3600}")
                    : TokenReply.ok("{\"access_token\":\"access-1\",\"expires_in\":1,"
                            + "\"refresh_token\":\"refresh-1\"}");
        });
        OAuth2TokenService service = service(browserWithDefaultCallback());

        assertThat(service.accessToken()).isEqualTo("access-1");
        clock.advance(Duration.ofSeconds(2));
        assertThat(service.accessToken()).isEqualTo("access-2");

        assertThat(authorizationUris).hasSize(2);
        assertThat(tokenForms).hasSize(3);
        assertThat(tokenForms.get(1)).containsEntry("grant_type", "refresh_token");
        assertThat(tokenForms.get(2)).containsEntry("grant_type", "authorization_code");
    }

    @Test
    void reportsTokenErrorWithoutLeakingResponseDetails() {
        tokenResponder.set(form -> TokenReply.error(400, "{\"error\":\"invalid_grant\","
                + "\"error_description\":\"super-secret-description access-token-should-not-leak\"}"));
        OAuth2TokenService service = service(browserWithDefaultCallback());

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_TOKEN_ERROR");
        assertThat(ex.getMessage()).contains("HTTP 400", "invalid_grant")
                .doesNotContain("super-secret-description", "access-token-should-not-leak");
        assertThat(ex.getHint()).doesNotContain("super-secret-description");
    }

    @Test
    void rejectsInvalidTokenPayload() {
        tokenResponder.set(form -> TokenReply.ok("{\"refresh_token\":\"only-refresh\"}"));
        OAuth2TokenService missingAccessToken = service(browserWithDefaultCallback());
        SpringLensException ex = catchThrowableOfType(missingAccessToken::accessToken, SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_TOKEN_ERROR");
        assertThat(ex.getMessage()).doesNotContain("only-refresh");

        tokenResponder.set(form -> TokenReply.ok("not json at all"));
        OAuth2TokenService invalidJson = service(browserWithDefaultCallback());
        ex = catchThrowableOfType(invalidJson::accessToken, SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_TOKEN_ERROR");
        assertThat(ex.getMessage()).contains("invalid JSON").doesNotContain("not json at all");
    }

    @Test
    void rejectsOversizedTokenResponse() {
        tokenResponder.set(form -> TokenReply.ok("{\"access_token\":\"" + "a".repeat(1024 * 1024) + "\"}"));
        OAuth2TokenService service = service(browserWithDefaultCallback());

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_TOKEN_ERROR");
        assertThat(ex.getMessage()).contains("exceeds");
    }

    @Test
    void neverFollowsTokenEndpointRedirect() {
        properties.getOauth2().setTokenUri(baseUrl() + "/redirect");
        OAuth2TokenService service = service(browserWithDefaultCallback());

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_TOKEN_ERROR");
        assertThat(ex.getMessage()).contains("HTTP 302");
        assertThat(redirectHits).hasValue(1);
        assertThat(tokenRequests).hasValue(0);
    }

    @Test
    void rejectsCallbackStateMismatch() throws Exception {
        OAuth2TokenService service = service(browserSending(
                params -> "code=auth-code-123&state=wrong-state"));

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_AUTHORIZATION_FAILED");
        assertThat(ex.getMessage()).contains("state mismatch");
        assertThat(tokenRequests).hasValue(0);
        assertThat(callbackServed.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(callbackStatus.get()).isEqualTo(400);
        assertPortReusable(properties.getOauth2().getRedirectUri());
    }

    @Test
    void handlesAuthorizationErrorFromIdentityProvider() throws Exception {
        OAuth2TokenService service = service(browserSending(params -> "error=access_denied"
                + "&error_description=secret-description-should-not-leak"
                + "&state=" + encode(params.get("state"))));

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_AUTHORIZATION_FAILED");
        assertThat(ex.getMessage()).contains("access_denied").doesNotContain("secret-description");
        assertThat(tokenRequests).hasValue(0);
        assertThat(callbackServed.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(callbackStatus.get()).isEqualTo(400);
    }

    @Test
    void reportsMissingAuthorizationCode() throws Exception {
        OAuth2TokenService service = service(browserSending(
                params -> "state=" + encode(params.get("state"))));

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_AUTHORIZATION_FAILED");
        assertThat(tokenRequests).hasValue(0);
        assertThat(callbackServed.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(callbackStatus.get()).isEqualTo(400);
    }

    @Test
    void timesOutAndReleasesCallbackPort() throws Exception {
        properties.getOauth2().setAuthorizationTimeout(Duration.ofMillis(150));
        OAuth2TokenService service = service(recordingBrowser());

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_AUTHORIZATION_TIMEOUT");
        assertThat(ex.getMessage()).contains("150 ms");
        assertThat(tokenRequests).hasValue(0);
        assertThat(authorizationUris).hasSize(1);
        assertPortReusable(properties.getOauth2().getRedirectUri());
    }

    @Test
    void reportsBrowserLaunchFailureAndReleasesCallbackPort() throws Exception {
        OAuth2TokenService service = service(uri -> {
            throw new IOException("no graphical session");
        });

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_AUTHORIZATION_FAILED");
        assertThat(ex.getMessage()).doesNotContain("no graphical session");
        assertThat(tokenRequests).hasValue(0);
        assertPortReusable(properties.getOauth2().getRedirectUri());
    }

    @Test
    void rejectsPlaintextHttpForRemoteOAuth2EndpointsAtRuntime() {
        properties.getOauth2().setAuthorizationUri("http://auth.example.com/auth");
        properties.getOauth2().setTokenUri("https://auth.example.com/token");
        OAuth2TokenService service = new OAuth2TokenService(restClient(), new LocalhostGuard(true), properties,
                jsonMapper, clock, recordingBrowser());

        SpringLensException authorization = catchThrowableOfType(service::accessToken, SpringLensException.class);
        assertThat(authorization).isNotNull();
        assertThat(authorization.getCode()).isEqualTo("OAUTH2_CONFIGURATION_ERROR");
        assertThat(authorization.getMessage()).contains("https");

        properties.getOauth2().setAuthorizationUri("https://auth.example.com/auth");
        properties.getOauth2().setTokenUri("http://auth.example.com/token");
        SpringLensException token = catchThrowableOfType(service::accessToken, SpringLensException.class);
        assertThat(token).isNotNull();
        assertThat(token.getCode()).isEqualTo("OAUTH2_CONFIGURATION_ERROR");
        assertThat(token.getMessage()).contains("https");
        assertThat(tokenRequests).hasValue(0);
        assertThat(authorizationUris).isEmpty();
    }

    @Test
    void reusesPreparedTokenWhenRefreshThresholdCrossesBeforeExecutionInAnotherThread() throws Exception {
        tokenResponder.set(form -> {
            if ("refresh_token".equals(form.get("grant_type"))) {
                return TokenReply.ok("{\"access_token\":\"access-2\",\"expires_in\":3600}");
            }
            return TokenReply.ok("{\"access_token\":\"access-1\",\"expires_in\":1,\"refresh_token\":\"refresh-1\"}");
        });
        properties.setTargetBaseUrl(baseUrl());
        OAuth2TokenService service = service(browserWithDefaultCallback());
        TargetHttpClient targetClient = new TargetHttpClient(restClient(), new LocalhostGuard(), properties,
                jsonMapper, service);

        PreparedRequest request = targetClient.prepare("GET", "/target", null, null);
        targetClient.prepareAuthorization(request);
        // Simulate the token crossing its refresh threshold between preflight and execution.
        clock.advance(Duration.ofSeconds(2));

        TraceCoordinator traceCoordinator = new TraceCoordinator();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            HttpCallResult result = executor.submit(
                    () -> traceCoordinator.runExclusive(() -> targetClient.execute(request)))
                    .get(3, TimeUnit.SECONDS);
            assertThat(result.statusCode()).isEqualTo(200);
        }
        finally {
            executor.shutdownNow();
        }

        assertThat(targetAuthorization.get()).isEqualTo("Bearer access-1");
        assertThat(tokenRequests).hasValue(1);
        assertThat(authorizationUris).hasSize(1);
    }

    @Test
    void reportsConfigurationErrorWhenDisabled() {
        SpringLensProperties disabled = new SpringLensProperties();
        OAuth2TokenService service = new OAuth2TokenService(restClient(), new LocalhostGuard(), disabled, jsonMapper,
                clock, recordingBrowser());

        SpringLensException ex = catchThrowableOfType(service::accessToken, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("OAUTH2_CONFIGURATION_ERROR");
    }

    private OAuth2TokenService service(BrowserLauncher browserLauncher) {
        return new OAuth2TokenService(restClient(), new LocalhostGuard(), properties, jsonMapper, clock,
                browserLauncher);
    }

    private static org.springframework.web.client.RestClient restClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        org.springframework.http.client.JdkClientHttpRequestFactory factory =
                new org.springframework.http.client.JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return org.springframework.web.client.RestClient.builder().requestFactory(factory).build();
    }

    private BrowserLauncher browserWithDefaultCallback() {
        return browserSending(params -> "code=auth-code-123&state=" + encode(params.get("state")));
    }

    private BrowserLauncher browserSending(Function<Map<String, String>, String> callbackQuery) {
        return authorizationUri -> {
            Map<String, String> params = recordAuthorization(authorizationUri);
            Thread thread = new Thread(() -> {
                try {
                    String callbackUrl = params.get("redirect_uri") + "?" + callbackQuery.apply(params);
                    HttpRequest request = HttpRequest.newBuilder(URI.create(callbackUrl)).GET().build();
                    HttpResponse<String> response = callbackHttp.send(request, HttpResponse.BodyHandlers.ofString());
                    callbackStatus.set(response.statusCode());
                }
                catch (Exception ex) {
                    callbackFailure.set(ex);
                }
                finally {
                    callbackServed.countDown();
                }
            }, "test-oauth2-browser-callback");
            thread.setDaemon(true);
            thread.start();
        };
    }

    private BrowserLauncher recordingBrowser() {
        return this::recordAuthorization;
    }

    private Map<String, String> recordAuthorization(URI authorizationUri) {
        Map<String, String> params = parseQuery(authorizationUri.getRawQuery());
        capturedAuthorizationParams.set(params);
        authorizationUris.add(authorizationUri);
        return params;
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + idp.getAddress().getPort();
    }

    private void handleToken(HttpExchange exchange) throws IOException {
        try {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> form = parseForm(body);
            tokenRequests.incrementAndGet();
            tokenForms.add(form);
            lastTokenContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            TokenReply reply = tokenResponder.get().apply(form);
            int status = reply.status();
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
        catch (Throwable ex) {
            tokenHandlerFailure.compareAndSet(null, ex);
            byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(500, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
        finally {
            exchange.close();
        }
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> result = new LinkedHashMap<>();
        if (body == null || body.isEmpty()) {
            return result;
        }
        for (String pair : body.split("&")) {
            int index = pair.indexOf('=');
            String name = URLDecoder.decode(index < 0 ? pair : pair.substring(0, index), StandardCharsets.UTF_8);
            String value = index < 0 ? ""
                    : URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8);
            result.put(name, value);
        }
        return result;
    }

    private static Map<String, String> parseQuery(String query) {
        return parseForm(query);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String s256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private static void assertPortReusable(String redirectUri) throws Exception {
        URI uri = URI.create(redirectUri);
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), uri.getPort()));
        }
    }

    private record TokenReply(int status, String body) {

        static TokenReply ok(String body) {
            return new TokenReply(200, body);
        }

        static TokenReply error(int status, String body) {
            return new TokenReply(status, body);
        }
    }

    private static final class MutableClock extends Clock {

        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration duration) {
            current = current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
