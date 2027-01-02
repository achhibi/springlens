package dev.springlens.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ActuatorClientTest {

    private HttpServer server;
    private ActuatorClient client;
    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();
    private final AtomicReference<String> lastAuthorization = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        client = newClient("http://127.0.0.1:" + server.getAddress().getPort() + "/actuator/");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static ActuatorClient newClient(String actuatorBaseUrl) {
        return buildClient(actuatorBaseUrl, false, null);
    }

    private static ActuatorClient buildClient(String actuatorBaseUrl, boolean applyToActuator,
            AccessTokenProvider tokenProvider) {
        SpringLensProperties properties = new SpringLensProperties();
        properties.setActuatorBaseUrl(actuatorBaseUrl);
        properties.getOauth2().setEnabled(applyToActuator || tokenProvider != null);
        properties.getOauth2().setApplyToActuator(applyToActuator);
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
        return new ActuatorClient(restClient, new LocalhostGuard(), properties, JsonMapper.builder().build(),
                tokenProvider);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        lastMethod.set(exchange.getRequestMethod());
        lastPath.set(path);
        lastBody.set(body);
        lastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
        lastAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        if (path.equals("/actuator/beans")) {
            respond(exchange, 200, "application/json", "{\"contexts\":{\"app\":{\"beans\":{}}}}");
        }
        else if (path.equals("/actuator/missing")) {
            respond(exchange, 404, "application/json", "{\"error\":\"Not Found\"}");
        }
        else if (path.equals("/actuator/denied")) {
            respond(exchange, 403, "application/json", "{\"error\":\"Forbidden\"}");
        }
        else if (path.equals("/actuator/unauthorized")) {
            respond(exchange, 401, "text/plain", "unauthorized");
        }
        else if (path.equals("/actuator/boom")) {
            respond(exchange, 500, "text/plain", "db password=hunter2 leaked in stack trace");
        }
        else if (path.equals("/actuator/garbage")) {
            respond(exchange, 200, "text/html", "<html>not json</html>");
        }
        else if (path.equals("/actuator/empty")) {
            respond(exchange, 200, "application/json", "   ");
        }
        else if (path.equals("/actuator/loggers/com.example.OrderService")) {
            if ("GET".equals(exchange.getRequestMethod())) {
                respond(exchange, 200, "application/json",
                        "{\"configuredLevel\":\"debug\",\"effectiveLevel\":\"DEBUG\"}");
            }
            else {
                respond(exchange, 204, null, "");
            }
        }
        else if (path.equals("/actuator/loggers/com.example.Inherited")) {
            if ("GET".equals(exchange.getRequestMethod())) {
                respond(exchange, 200, "application/json", "{\"configuredLevel\":null,\"effectiveLevel\":\"INFO\"}");
            }
            else {
                respond(exchange, 204, null, "");
            }
        }
        else if (path.equals("/actuator/loggers/com.example.Rejected")) {
            if ("GET".equals(exchange.getRequestMethod())) {
                respond(exchange, 200, "application/json", "{\"effectiveLevel\":\"INFO\"}");
            }
            else {
                respond(exchange, 400, "application/json", "{\"error\":\"bad level\"}");
            }
        }
        else if (path.equals("/actuator/loggers/com.example.BadPayload")) {
            respond(exchange, 200, "application/json", "[1,2,3]");
        }
        else if (path.startsWith("/actuator/loggers/")) {
            respond(exchange, 404, "application/json", "{\"error\":\"not found\"}");
        }
        else if (path.equals("/actuator/wrong-payload")) {
            respond(exchange, 200, "application/json", "[1,2,3]");
        }
        else {
            respond(exchange, 404, "text/plain", "not found");
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        if (status == 204 || body.isEmpty()) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (contentType != null) {
            exchange.getResponseHeaders().add("Content-Type", contentType);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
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

    @Test
    void getJsonReturnsParsedTreeAndUsesActuatorBaseUrl() {
        JsonNode node = client.getJson("/beans");

        assertThat(node.get("contexts").has("app")).isTrue();
        assertThat(lastMethod.get()).isEqualTo("GET");
        assertThat(lastPath.get()).isEqualTo("/actuator/beans");
    }

    @Test
    void mapsActuatorHttpErrorsToStableCodesWithHints() {
        SpringLensException notFound = catchThrowableOfType(
                () -> client.getJson("/missing"), SpringLensException.class);
        assertThat(notFound.getCode()).isEqualTo("ACTUATOR_ENDPOINT_NOT_FOUND");
        assertThat(notFound.getHint()).contains("management.endpoints.web.exposure.include");

        SpringLensException denied = catchThrowableOfType(
                () -> client.getJson("/denied"), SpringLensException.class);
        assertThat(denied.getCode()).isEqualTo("ACTUATOR_ACCESS_DENIED");
        assertThat(denied.getMessage()).contains("403");

        SpringLensException unauthorized = catchThrowableOfType(
                () -> client.getJson("/unauthorized"), SpringLensException.class);
        assertThat(unauthorized.getCode()).isEqualTo("ACTUATOR_ACCESS_DENIED");
    }

    @Test
    void sendsOAuth2BearerTokenToActuatorOnlyWhenEnabled() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/actuator/";
        AtomicInteger calls = new AtomicInteger();
        AccessTokenProvider provider = () -> {
            calls.incrementAndGet();
            return "actuator-token";
        };

        ActuatorClient withToken = buildClient(url, true, provider);
        withToken.getJson("/beans");
        assertThat(lastAuthorization.get()).isEqualTo("Bearer actuator-token");
        assertThat(calls).hasValue(1);

        ActuatorClient withoutToken = buildClient(url, false, provider);
        withoutToken.getJson("/beans");
        assertThat(lastAuthorization.get()).isNull();
        assertThat(calls).hasValue(1);
    }

    @Test
    void prepareAuthorizationAcquiresTokenWithoutActuatorRequest() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/actuator/";
        AtomicInteger calls = new AtomicInteger();
        ActuatorClient withToken = buildClient(url, true, () -> {
            calls.incrementAndGet();
            return "actuator-token";
        });
        lastPath.set(null);

        withToken.prepareAuthorization();

        assertThat(calls).hasValue(1);
        assertThat(lastPath.get()).isNull();

        ActuatorClient disabled = buildClient(url, false, () -> {
            calls.incrementAndGet();
            return "unused-token";
        });
        disabled.prepareAuthorization();
        assertThat(calls).hasValue(1);
    }

    @Test
    void sendReusesPreparedTokenUntilCleared() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/actuator/";
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> token = new AtomicReference<>("prepared-token");
        ActuatorClient withToken = buildClient(url, true, () -> {
            calls.incrementAndGet();
            return token.get();
        });

        withToken.prepareAuthorization();
        // The cached token now crosses its refresh threshold; Actuator calls must reuse it.
        token.set("refreshed-token");
        withToken.getLoggerLevels("com.example.OrderService");
        withToken.setLoggerLevel("com.example.OrderService", "DEBUG");

        assertThat(lastAuthorization.get()).isEqualTo("Bearer prepared-token");
        assertThat(calls).hasValue(1);

        withToken.clearPreparedAuthorization();
        withToken.getJson("/beans");
        assertThat(lastAuthorization.get()).isEqualTo("Bearer refreshed-token");
        assertThat(calls).hasValue(2);
    }

    @Test
    void reportsOAuth2HintWhenActuatorRejectsBearerToken() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/actuator/";
        ActuatorClient withToken = buildClient(url, true, () -> "rejected-token");

        SpringLensException ex = catchThrowableOfType(() -> withToken.getJson("/denied"), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("ACTUATOR_ACCESS_DENIED");
        assertThat(ex.getHint()).contains("OAuth2 access token");
        assertThat(ex.getMessage()).doesNotContain("rejected-token");
    }

    @Test
    void masksSecretsInErrorSnippetsAndCapsThem() {
        SpringLensException ex = catchThrowableOfType(() -> client.getJson("/boom"), SpringLensException.class);

        assertThat(ex.getCode()).isEqualTo("ACTUATOR_HTTP_ERROR");
        assertThat(ex.getMessage()).contains("HTTP 500");
        assertThat(ex.getMessage()).doesNotContain("hunter2").contains("***MASKED***");
    }

    @Test
    void reportsInvalidJsonAndEmptyResponses() {
        assertCode("ACTUATOR_INVALID_RESPONSE", () -> client.getJson("/garbage"));
        assertCode("ACTUATOR_INVALID_RESPONSE", () -> client.getJson("/empty"));
    }

    @Test
    void readsLoggerLevelsNormalizedToUpperCase() {
        LoggerLevels levels = client.getLoggerLevels("com.example.OrderService");
        assertThat(levels.configuredLevel()).isEqualTo("DEBUG");
        assertThat(levels.effectiveLevel()).isEqualTo("DEBUG");
        assertThat(lastPath.get()).isEqualTo("/actuator/loggers/com.example.OrderService");

        LoggerLevels inherited = client.getLoggerLevels("com.example.Inherited");
        assertThat(inherited.configuredLevel()).isNull();
        assertThat(inherited.effectiveLevel()).isEqualTo("INFO");

        assertCode("LOGGER_NOT_FOUND", () -> client.getLoggerLevels("com.example.Unknown"));
    }

    @Test
    void setsLoggerLevelWithJsonBodyAndSupportsNullToClearOverride() {
        client.setLoggerLevel("com.example.OrderService", "DEBUG");
        assertThat(lastMethod.get()).isEqualTo("POST");
        assertThat(lastPath.get()).isEqualTo("/actuator/loggers/com.example.OrderService");
        assertThat(lastBody.get()).isEqualTo("{\"configuredLevel\":\"DEBUG\"}");
        assertThat(lastContentType.get()).startsWith("application/json");

        client.setLoggerLevel("com.example.Inherited", null);
        assertThat(lastBody.get()).isEqualTo("{\"configuredLevel\":null}");
        assertThat(lastContentType.get()).startsWith("application/json");

        assertCode("LOGGER_LEVEL_REJECTED", () -> client.setLoggerLevel("com.example.Rejected", "VERBOSE"));
    }

    @Test
    void treatsLoggerEndpoint404AsLoggerNotFound() {
        SpringLensException ex = catchThrowableOfType(
                () -> client.setLoggerLevel("com.example.Unknown", "DEBUG"), SpringLensException.class);
        assertThat(ex.getCode()).isEqualTo("LOGGER_NOT_FOUND");
    }

    @Test
    void encodesLoggerNameForThePathSegment() {
        assertThat(ActuatorClient.encodeLoggerName("com.example.OrderService"))
                .isEqualTo("com.example.OrderService");
        assertThat(ActuatorClient.encodeLoggerName("com.example.My Service"))
                .isEqualTo("com.example.My%20Service");
        assertThat(ActuatorClient.encodeLoggerName("com.example.A#B?C")).doesNotContain("#", "?");
    }

    @Test
    void mapsUnreachableTargetAndNonLocalhostActuatorBase() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        ActuatorClient down = newClient("http://127.0.0.1:" + closedPort + "/actuator");
        assertCode("TARGET_UNREACHABLE", () -> down.getJson("/beans"));
        SpringLensException ex = catchThrowableOfType(() -> down.getLoggerLevels("com.example.X"),
                SpringLensException.class);
        assertThat(ex.getCode()).isEqualTo("TARGET_UNREACHABLE");

        ActuatorClient remote = newClient("http://example.com:8080/actuator");
        assertCode("NON_LOCALHOST_BLOCKED", () -> remote.getJson("/beans"));
    }

    @Test
    void unexpectedLoggerPayloadsAreRejected() {
        assertCode("ACTUATOR_INVALID_RESPONSE", () -> client.getLoggerLevels("com.example.BadPayload"));
    }
}
