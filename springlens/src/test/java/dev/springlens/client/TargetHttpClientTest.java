package dev.springlens.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;
import dev.springlens.oauth2.AccessTokenProvider;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.security.SecretMasker;
import dev.springlens.client.TargetHttpClient.PreparedRequest;
import tools.jackson.databind.json.JsonMapper;

class TargetHttpClientTest {

    private HttpServer server;
    private SpringLensProperties properties;
    private TargetHttpClient client;
    private final AtomicReference<CapturedRequest> lastRequest = new AtomicReference<>();
    private final AtomicInteger ordersHits = new AtomicInteger();

    private record CapturedRequest(String method, String path, String body, String contentType, String traceHeader,
            String accept, String authorization) {
    }

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        properties = new SpringLensProperties();
        properties.setTargetBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        client = newClient(properties);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static TargetHttpClient newClient(SpringLensProperties props) {
        return newClient(props, null);
    }

    private static TargetHttpClient newClient(SpringLensProperties props, AccessTokenProvider tokenProvider) {
        java.net.http.HttpClient httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .version(java.net.http.HttpClient.Version.HTTP_1_1)
                .build();
        org.springframework.http.client.JdkClientHttpRequestFactory factory =
                new org.springframework.http.client.JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(5));
        org.springframework.web.client.RestClient restClient = org.springframework.web.client.RestClient.builder()
                .requestFactory(factory)
                .build();
        return new TargetHttpClient(restClient, new LocalhostGuard(), props, JsonMapper.builder().build(),
                tokenProvider);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getRawQuery();
        String fullPath = query == null ? path : path + "?" + query;
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        lastRequest.set(new CapturedRequest(
                exchange.getRequestMethod(),
                fullPath,
                body,
                exchange.getRequestHeaders().getFirst("Content-Type"),
                exchange.getRequestHeaders().getFirst("X-Trace-Id"),
                exchange.getRequestHeaders().getFirst("Accept"),
                exchange.getRequestHeaders().getFirst("Authorization")));
        switch (path) {
            case "/api/orders" -> {
                ordersHits.incrementAndGet();
                respond(exchange, 200, "application/json", "{\"ok\":true}");
            }
            case "/echo" -> respond(exchange, 201, "application/json", "{\"echo\":true}");
            case "/missing" -> respond(exchange, 404, "application/json", "{\"error\":\"not found\"}");
            case "/boom" -> respond(exchange, 500, "text/plain", "internal error");
            case "/redirect" -> {
                exchange.getResponseHeaders().add("Location", "/api/orders");
                respond(exchange, 302, "text/plain", "redirecting");
            }
            case "/secret" -> respond(exchange, 200, "application/json",
                    "{\"password\":\"hunter2\",\"token\":\"abc123\",\"safe\":\"visible\"}");
            case "/large" -> respond(exchange, 200, "text/plain", "a".repeat(5000));
            case "/binary" -> respondBytes(exchange, 200, "application/octet-stream",
                    new byte[] { 0, 1, 2, 3, 0, 4 });
            case "/binary-unknown-type" -> respondBytes(exchange, 200, null, new byte[] { 0, 1, 2, 0 });
            case "/empty" -> respondBytes(exchange, 200, "text/plain", new byte[0]);
            default -> respond(exchange, 404, "text/plain", "unknown");
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        respondBytes(exchange, status, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void respondBytes(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        if (contentType != null) {
            exchange.getResponseHeaders().add("Content-Type", contentType);
        }
        if (body.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static void assertCode(String expectedCode, ThrowingRunnable action) {
        SpringLensException ex = catchThrowableOfType(action::run, SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(expectedCode);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    // ------------------------------------------------------------------ calls

    @Test
    void getReturnsStatusDurationPreviewAndSendsQueryString() {
        HttpCallResult result = client.call("GET", "/api/orders?page=0&size=5", null, null);

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.durationMs()).isGreaterThanOrEqualTo(0);
        assertThat(result.transportFailed()).isFalse();
        assertThat(result.responsePreview()).isEqualTo("{\"ok\":true}");
        assertThat(result.responsePreviewTruncated()).isFalse();
        assertThat(lastRequest.get().method()).isEqualTo("GET");
        assertThat(lastRequest.get().path()).isEqualTo("/api/orders?page=0&size=5");
    }

    @Test
    void postSendsBodyHeadersAndDefaultsContentTypeToJson() {
        HttpCallResult result = client.call("POST", "/echo",
                "{\"Accept\":\"application/json\",\"X-Trace-Id\":\"trace-1\"}",
                "{\"orderId\":42}");

        assertThat(result.statusCode()).isEqualTo(201);
        CapturedRequest sent = lastRequest.get();
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.body()).isEqualTo("{\"orderId\":42}");
        assertThat(sent.contentType()).startsWith("application/json");
        assertThat(sent.traceHeader()).isEqualTo("trace-1");
        assertThat(sent.accept()).isEqualTo("application/json");
    }

    @Test
    void postWithoutBodySendsNoBodyAndKeepsExplicitContentType() {
        HttpCallResult noBody = client.call("POST", "/echo", null, null);
        assertThat(noBody.statusCode()).isEqualTo(201);
        assertThat(lastRequest.get().body()).isEmpty();

        HttpCallResult explicit = client.call("POST", "/echo",
                "{\"Content-Type\":\"text/plain\",\"Accept\":\"text/plain\"}", "hello");
        assertThat(explicit.statusCode()).isEqualTo(201);
        assertThat(lastRequest.get().contentType()).startsWith("text/plain");
        assertThat(lastRequest.get().body()).isEqualTo("hello");
    }

    @Test
    void headAndOptionsAreAllowed() {
        HttpCallResult head = client.call("HEAD", "/api/orders", null, null);
        assertThat(head.statusCode()).isEqualTo(200);
        assertThat(lastRequest.get().method()).isEqualTo("HEAD");

        HttpCallResult options = client.call("OPTIONS", "/api/orders", null, null);
        assertThat(options.statusCode()).isEqualTo(200);
        assertThat(lastRequest.get().method()).isEqualTo("OPTIONS");
    }

    @Test
    void returns4xxAnd5xxAsNormalResultsInsteadOfThrowing() {
        HttpCallResult notFound = client.call("GET", "/missing", null, null);
        assertThat(notFound.statusCode()).isEqualTo(404);
        assertThat(notFound.responsePreview()).isEqualTo("{\"error\":\"not found\"}");
        assertThat(notFound.transportFailed()).isFalse();

        HttpCallResult serverError = client.call("GET", "/boom", null, null);
        assertThat(serverError.statusCode()).isEqualTo(500);
        assertThat(serverError.responsePreview()).isEqualTo("internal error");
    }

    @Test
    void neverFollowsRedirects() {
        HttpCallResult result = client.call("GET", "/redirect", null, null);

        assertThat(result.statusCode()).isEqualTo(302);
        assertThat(ordersHits.get()).isZero();
    }

    @Test
    void masksSecretsInTheResponsePreview() {
        HttpCallResult result = client.call("GET", "/secret", null, null);

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.responsePreview())
                .doesNotContain("hunter2", "abc123")
                .contains(SecretMasker.MASK)
                .contains("visible");
    }

    @Test
    void truncatesLongResponsePreviewsToOneKiB() {
        HttpCallResult result = client.call("GET", "/large", null, null);

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.responsePreview()).hasSize(TargetHttpClient.PREVIEW_MAX_CHARS);
        assertThat(result.responsePreviewTruncated()).isTrue();
    }

    @Test
    void omitsDeclaredBinaryResponsesAndDetectsNullBytes() {
        HttpCallResult binary = client.call("GET", "/binary", null, null);
        assertThat(binary.statusCode()).isEqualTo(200);
        assertThat(binary.responsePreview()).startsWith("[binary response omitted");
        assertThat(binary.responsePreviewTruncated()).isTrue();

        HttpCallResult unknown = client.call("GET", "/binary-unknown-type", null, null);
        assertThat(unknown.statusCode()).isEqualTo(200);
        assertThat(unknown.responsePreview()).isEqualTo("[binary response omitted]");
        assertThat(unknown.responsePreviewTruncated()).isTrue();
    }

    @Test
    void emptyBodyProducesEmptyPreview() {
        HttpCallResult result = client.call("GET", "/empty", null, null);

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.responsePreview()).isEmpty();
        assertThat(result.responsePreviewTruncated()).isFalse();
    }

    @Test
    void returnsTransportErrorWhenTargetIsUnreachable() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        SpringLensProperties down = new SpringLensProperties();
        down.setTargetBaseUrl("http://127.0.0.1:" + closedPort);
        TargetHttpClient downClient = newClient(down);

        HttpCallResult result = downClient.call("GET", "/api/orders", null, null);

        assertThat(result.statusCode()).isNull();
        assertThat(result.transportFailed()).isTrue();
        assertThat(result.transportError()).isNotBlank();
        assertThat(result.responsePreview()).isNull();
    }

    // ------------------------------------------------------------------ oauth2

    @Test
    void injectsOAuth2BearerTokenWhenEnabled() {
        properties.getOauth2().setEnabled(true);
        AtomicInteger calls = new AtomicInteger();
        TargetHttpClient oauthClient = newClient(properties, () -> {
            calls.incrementAndGet();
            return "access-token-value";
        });

        HttpCallResult result = oauthClient.call("GET", "/api/orders", null, null);

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(lastRequest.get().authorization()).isEqualTo("Bearer access-token-value");
        assertThat(calls).hasValue(1);
        assertThat(oauthClient.prepare("GET", "/api/orders", null, null).toString())
                .doesNotContain("access-token-value");
    }

    @Test
    void prepareAuthorizationAcquiresTokenBeforeAnyNetworkCall() {
        properties.getOauth2().setEnabled(true);
        AtomicInteger calls = new AtomicInteger();
        TargetHttpClient oauthClient = newClient(properties, () -> {
            calls.incrementAndGet();
            return "warm-token";
        });

        PreparedRequest request = oauthClient.prepare("GET", "/api/orders", null, null);
        oauthClient.prepareAuthorization(request);

        assertThat(calls).hasValue(1);
        assertThat(ordersHits.get()).isZero();
    }

    @Test
    void executeReusesPreflightTokenEvenAfterRefreshThresholdCrosses() {
        properties.getOauth2().setEnabled(true);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> token = new AtomicReference<>("preflight-token");
        TargetHttpClient oauthClient = newClient(properties, () -> {
            calls.incrementAndGet();
            return token.get();
        });

        PreparedRequest request = oauthClient.prepare("GET", "/api/orders", null, null);
        oauthClient.prepareAuthorization(request);
        // The cached token now crosses its refresh threshold; execution must not refresh it.
        token.set("refreshed-token");
        HttpCallResult result = oauthClient.execute(request);

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(lastRequest.get().authorization()).isEqualTo("Bearer preflight-token");
        assertThat(calls).hasValue(1);
        assertThat(request.toString()).doesNotContain("preflight-token");
    }

    @Test
    void explicitAuthorizationHeaderTakesPrecedenceOverOAuth2() {
        properties.getOauth2().setEnabled(true);
        AtomicInteger calls = new AtomicInteger();
        TargetHttpClient oauthClient = newClient(properties, () -> {
            calls.incrementAndGet();
            return "automatic-token";
        });

        HttpCallResult result = oauthClient.call("GET", "/api/orders",
                "{\"authorization\":\"Bearer manual-token\"}", null);

        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(lastRequest.get().authorization()).isEqualTo("Bearer manual-token");
        assertThat(calls).hasValue(0);
    }

    @Test
    void disabledOAuth2NeverCallsProvider() {
        AtomicInteger calls = new AtomicInteger();
        TargetHttpClient oauthClient = newClient(properties, () -> {
            calls.incrementAndGet();
            return "unused-token";
        });

        oauthClient.call("GET", "/api/orders", null, null);

        assertThat(lastRequest.get().authorization()).isNull();
        assertThat(calls).hasValue(0);
    }

    @Test
    void rejectsEmptyOrUnsafeOAuth2AccessToken() {
        properties.getOauth2().setEnabled(true);
        TargetHttpClient empty = newClient(properties, () -> " ");
        assertCode("OAUTH2_TOKEN_ERROR", () -> empty.call("GET", "/api/orders", null, null));

        TargetHttpClient control = newClient(properties, () -> "bad\r\nX-Injected: 1");
        assertCode("OAUTH2_TOKEN_ERROR", () -> control.call("GET", "/api/orders", null, null));
        assertThat(ordersHits.get()).isZero();
    }

    // -------------------------------------------------------------- validation

    @Test
    void prepareValidatesMethodWithoutAnyNetworkCall() {
        PreparedRequest get = client.prepare(" get ", "/api/orders", null, null);
        assertThat(get.method()).isEqualTo("GET");
        assertThat(get.uri().toString()).isEqualTo(properties.getTargetBaseUrl() + "/api/orders");

        assertCode("INVALID_HTTP_METHOD", () -> client.prepare(null, "/x", null, null));
        assertCode("INVALID_HTTP_METHOD", () -> client.prepare("  ", "/x", null, null));
        for (String method : new String[] { "PUT", "PATCH", "DELETE", "TRACE", "CONNECT" }) {
            assertCode("METHOD_NOT_ALLOWED", () -> client.prepare(method, "/x", null, null));
        }
        assertThat(ordersHits.get()).isZero();
    }

    @Test
    void prepareRejectsUnsafePaths() {
        assertCode("INVALID_PATH", () -> client.prepare("GET", null, null, null));
        assertCode("INVALID_PATH", () -> client.prepare("GET", "", null, null));
        assertCode("INVALID_PATH", () -> client.prepare("GET", "api/orders", null, null));
        assertCode("INVALID_PATH", () -> client.prepare("GET", "//evil.com/path", null, null));
        assertCode("INVALID_PATH", () -> client.prepare("GET", "http://localhost:8080/api", null, null));
        assertCode("INVALID_PATH", () -> client.prepare("GET", "/api\r\nX-Injected: 1", null, null));
        assertCode("INVALID_PATH", () -> client.prepare("GET", "/api\\orders", null, null));
        assertCode("INVALID_PATH", () -> client.prepare("GET", "/api\u0000", null, null));

        // A query string pointing at another host does not change the actual host.
        PreparedRequest request = client.prepare("GET", "/api?next=http://evil.com", null, null);
        assertThat(request.uri().getHost()).isEqualTo("127.0.0.1");
    }

    @Test
    void prepareRejectsNonLocalhostBaseUrl() {
        SpringLensProperties remote = new SpringLensProperties();
        remote.setTargetBaseUrl("http://example.com:8080");
        TargetHttpClient remoteClient = newClient(remote);

        assertCode("NON_LOCALHOST_BLOCKED", () -> remoteClient.prepare("GET", "/api", null, null));
    }

    @Test
    void prepareValidatesHeadersJson() {
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "not-json", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "[\"Accept\"]", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"\":\"v\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"Bad Name\":\"v\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"X-Role\":[\"admin\"]}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"X-Role\":{\"a\":1}}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"X-Role\":null}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"Accept\":\"a\\r\\nX: y\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"Accept\":\"a\\tb\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"Accept\":\"a\\u0001b\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"Accept\":\"a\\u007fb\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x", "{\"Accept\":\"a\",\"accept\":\"b\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x",
                "{\"X-Big\":\"" + "a".repeat(TargetHttpClient.MAX_HEADER_VALUE_LENGTH + 1) + "\"}", null));
        assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x",
                "{\"X-Pad\":\"" + "a".repeat(TargetHttpClient.MAX_HEADERS_JSON_LENGTH) + "\"}", null));
        for (String restricted : new String[] { "Host", "Connection", "Content-Length", "Expect", "Upgrade",
                "Transfer-Encoding", "Proxy-Connection", "content-length" }) {
            assertCode("INVALID_HEADERS", () -> client.prepare("GET", "/x",
                    "{\"" + restricted + "\":\"value\"}", null));
        }

        StringBuilder many = new StringBuilder("{");
        for (int i = 0; i <= TargetHttpClient.MAX_HEADERS; i++) {
            if (i > 0) {
                many.append(',');
            }
            many.append("\"X-H").append(i).append("\":\"v\"");
        }
        many.append('}');
        assertCode("TOO_MANY_HEADERS", () -> client.prepare("GET", "/x", many.toString(), null));
    }

    @Test
    void prepareAcceptsScalarHeaderValuesAndConvertsThemToStrings() {
        PreparedRequest request = client.prepare("GET", "/x",
                "{\"X-Number\":5,\"X-Bool\":true,\"X-Text\":\"hello\"}", null);

        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("X-Number", "5");
        expected.put("X-Bool", "true");
        expected.put("X-Text", "hello");
        assertThat(request.headers()).containsExactlyInAnyOrderEntriesOf(expected);
        assertThat(request.toString()).doesNotContain("hello", "true");
    }

    @Test
    void prepareValidatesBodyRules() {
        assertThat(client.prepare("POST", "/x", null, "abc").body()).isEqualTo("abc");
        assertThat(client.prepare("POST", "/x", null, "").body()).isNull();
        assertThat(client.prepare("POST", "/x", null, null).body()).isNull();
        assertCode("BODY_NOT_ALLOWED", () -> client.prepare("GET", "/x", null, "abc"));
        assertCode("BODY_NOT_ALLOWED", () -> client.prepare("HEAD", "/x", null, "abc"));
        assertCode("BODY_NOT_ALLOWED", () -> client.prepare("OPTIONS", "/x", null, "abc"));
        String tooBig = "a".repeat(TargetHttpClient.MAX_BODY_BYTES + 1);
        assertCode("BODY_TOO_LARGE", () -> client.prepare("POST", "/x", null, tooBig));
        String atLimit = "a".repeat(TargetHttpClient.MAX_BODY_BYTES);
        assertThat(client.prepare("POST", "/x", null, atLimit).body()).hasSize(TargetHttpClient.MAX_BODY_BYTES);
    }
}
