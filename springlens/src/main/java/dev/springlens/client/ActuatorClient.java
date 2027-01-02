package dev.springlens.client;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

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
import dev.springlens.json.JsonNodes;
import dev.springlens.oauth2.AccessTokenProvider;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.security.SecretMasker;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Minimal Actuator client: reads JSON endpoints and reads/writes logger levels. Actuator calls
 * are unauthenticated by default; when {@code springlens.oauth2.enabled} and
 * {@code springlens.oauth2.apply-to-actuator} are both true, the configured OAuth2 bearer token
 * is attached. A protected endpoint otherwise (401/403) produces
 * {@link ErrorCodes#ACTUATOR_ACCESS_DENIED}.
 *
 * <p>All errors are converted to {@link SpringLensException} with a stable code and action hint.
 * Responses exceeding 16 MiB are rejected, error snippets are masked and truncated, and each URL
 * is revalidated by {@link LocalhostGuard} before the call.</p>
 */
@Component
public class ActuatorClient {

    private static final Logger log = LoggerFactory.getLogger(ActuatorClient.class);

    private static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SNIPPET_CHARS = 300;
    private static final String EXPOSE_HINT =
            "Expose the endpoint in the target application, e.g. management.endpoints.web.exposure.include="
                    + "health,info,beans,conditions,mappings,env,loggers,flyway.";
    private static final String SECURITY_HINT =
            "The Actuator endpoint appears to be secured. SpringLens does not authenticate Actuator calls by default; "
                    + "allow local access to /actuator/**, front the target with a gateway, or enable "
                    + "SPRINGLENS_OAUTH2_APPLY_TO_ACTUATOR=true with a token Actuator accepts.";

    private final RestClient restClient;
    private final LocalhostGuard guard;
    private final SpringLensProperties properties;
    private final JsonMapper jsonMapper;
    private final AccessTokenProvider tokenProvider;
    private final ThreadLocal<String> preparedBearerToken = new ThreadLocal<>();

    /**
     * Creates an Actuator client without OAuth2 bearer injection.
     *
     * @param restClient {@code RestClient} configured without redirection and with timeouts
     * @param guard local scope guard applied to each URL
     * @param properties SpringLens configuration (Actuator base URL)
     * @param jsonMapper Jackson mapper to parse JSON responses
     */
    public ActuatorClient(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper) {
        this(restClient, guard, properties, jsonMapper, null);
    }

    /**
     * Creates the Actuator client with optional OAuth2 bearer token injection.
     *
     * @param restClient {@code RestClient} configured without redirection and with timeouts
     * @param guard local scope guard applied to each URL
     * @param properties SpringLens configuration (Actuator base URL and OAuth2 settings)
     * @param jsonMapper Jackson mapper to parse JSON responses
     * @param tokenProvider optional OAuth2 token provider used when
     *        {@code springlens.oauth2.apply-to-actuator} is true
     */
    @Autowired
    public ActuatorClient(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper, AccessTokenProvider tokenProvider) {
        this.restClient = restClient;
        this.guard = guard;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.tokenProvider = tokenProvider;
    }

    private record RawResponse(int status, String body, String contentType) {
    }

    /**
     * Reads an Actuator endpoint (for example {@code /beans}) and returns the parsed JSON tree.
     *
     * @param endpointPath relative path of the endpoint, starting with {@code /}
     * @return the JSON tree of the response, never {@code null}
     * @throws SpringLensException codes {@link ErrorCodes#ACTUATOR_INVALID_RESPONSE} (empty
     *         response or invalid JSON), {@link ErrorCodes#ACTUATOR_RESPONSE_TOO_LARGE},
     *         {@link ErrorCodes#ACTUATOR_ACCESS_DENIED}, {@link ErrorCodes#ACTUATOR_ENDPOINT_NOT_FOUND},
     *         {@link ErrorCodes#ACTUATOR_HTTP_ERROR}, {@link ErrorCodes#TARGET_UNREACHABLE} or an
     *         error from {@link LocalhostGuard}
     */
    public JsonNode getJson(String endpointPath) {
        URI uri = buildActuatorUri(endpointPath);
        RawResponse response = send(HttpMethod.GET, uri, null);
        if (response.status() >= 200 && response.status() < 300) {
            try {
                JsonNode node = jsonMapper.readTree(response.body());
                if (node == null || node.isNull() || node.isMissingNode()) {
                    throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                            "Actuator endpoint '" + endpointPath + "' returned an empty response.", EXPOSE_HINT);
                }
                return node;
            }
            catch (JacksonException ex) {
                throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                        "Actuator endpoint '" + endpointPath + "' did not return valid JSON.", EXPOSE_HINT);
            }
        }
        throw mapError("GET", endpointPath, response, false);
    }

    /**
     * Reads the configured and effective levels of a logger.
     *
     * @param loggerName logger name (for example {@code com.example.OrderService})
     * @return the pair of levels; {@code configuredLevel} is {@code null} if the logger inherits
     *         its level
     * @throws SpringLensException code {@link ErrorCodes#LOGGER_NOT_FOUND} (HTTP 404) or a
     *         generic Actuator error
     */
    public LoggerLevels getLoggerLevels(String loggerName) {
        String path = "/loggers/" + encodeLoggerName(loggerName);
        URI uri = buildActuatorUri(path);
        RawResponse response = send(HttpMethod.GET, uri, null);
        if (response.status() == 404) {
            throw new SpringLensException(ErrorCodes.LOGGER_NOT_FOUND,
                    "Logger '" + loggerName + "' was not found, or the loggers endpoint is not exposed (HTTP 404).",
                    "Check the logger name (for example com.example.OrderService) and expose the loggers endpoint: "
                            + EXPOSE_HINT);
        }
        if (response.status() >= 200 && response.status() < 300) {
            try {
                JsonNode node = jsonMapper.readTree(response.body());
                if (node == null || !node.isObject()) {
                    throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                            "Actuator loggers endpoint returned an unexpected payload.");
                }
                return new LoggerLevels(normalizedLevel(node.get("configuredLevel")), normalizedLevel(node.get("effectiveLevel")));
            }
            catch (JacksonException ex) {
                throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                        "Actuator loggers endpoint did not return valid JSON.");
            }
        }
        throw mapError("GET", path, response, true);
    }

    /**
     * Sets (or clears when {@code level} is {@code null}) the configured level of a logger.
     * Spring Boot's {@code POST /actuator/loggers/{name}} accepts
     * {@code {"configuredLevel": null}} to remove the override and restore inheritance.
     *
     * @param loggerName logger name to modify
     * @param level new level ({@code TRACE}, {@code DEBUG}, {@code INFO}, {@code WARN},
     *        {@code ERROR}, {@code FATAL}, {@code OFF}) or {@code null} to clear
     * @throws SpringLensException code {@link ErrorCodes#LOGGER_LEVEL_REJECTED} (HTTP 400),
     *         {@link ErrorCodes#LOGGER_NOT_FOUND} or a generic Actuator error
     */
    public void setLoggerLevel(String loggerName, String level) {
        String path = "/loggers/" + encodeLoggerName(loggerName);
        URI uri = buildActuatorUri(path);
        var body = jsonMapper.createObjectNode();
        if (level == null) {
            body.putNull("configuredLevel");
        }
        else {
            body.put("configuredLevel", level);
        }
        RawResponse response = send(HttpMethod.POST, uri, jsonMapper.writeValueAsString(body));
        if (response.status() >= 200 && response.status() < 300) {
            return;
        }
        if (response.status() == 400) {
            throw new SpringLensException(ErrorCodes.LOGGER_LEVEL_REJECTED,
                    "Actuator rejected the log level '" + level + "' for logger '" + loggerName + "' (HTTP 400).",
                    "Use one of TRACE, DEBUG, INFO, WARN, ERROR, FATAL, OFF.");
        }
        throw mapError("POST", path, response, true);
    }

    /**
     * Acquires the OAuth2 access token before an operation that takes a trace lock or performs a
     * side effect, when {@code springlens.oauth2.apply-to-actuator} is enabled, and keeps it for
     * the subsequent Actuator calls of the current thread until
     * {@link #clearPreparedAuthorization()} is called.
     *
     * <p>This method performs no Actuator HTTP call. It is a no-op unless OAuth2 is enabled and
     * applied to Actuator. Reusing the pre-acquired token prevents a token refresh or browser flow
     * from happening inside a trace lock when the token crosses its refresh threshold during the
     * operation.</p>
     *
     * @throws SpringLensException with an {@code OAUTH2_*} code if authentication fails
     */
    public void prepareAuthorization() {
        if (usesOAuth2Bearer()) {
            preparedBearerToken.set(resolveBearerToken());
        }
    }

    /**
     * Releases the pre-acquired OAuth2 bearer token for the current thread.
     *
     * <p>Callers that invoke {@link #prepareAuthorization()} must call this method in a
     * {@code finally} block after the operation completes so that later Actuator calls resolve a
     * fresh token through the provider.</p>
     */
    public void clearPreparedAuthorization() {
        preparedBearerToken.remove();
    }

    private RawResponse send(HttpMethod method, URI uri, String jsonBody) {
        try {
            String resolvedToken = null;
            if (usesOAuth2Bearer()) {
                String prepared = preparedBearerToken.get();
                resolvedToken = prepared != null ? prepared : resolveBearerToken();
            }
            String bearerToken = resolvedToken;
            RestClient.RequestBodySpec spec = restClient.method(method).uri(uri).accept(MediaType.APPLICATION_JSON);
            if (bearerToken != null) {
                spec.headers(httpHeaders -> httpHeaders.set("Authorization", "Bearer " + bearerToken));
            }
            if (jsonBody != null) {
                spec.contentType(MediaType.APPLICATION_JSON).body(jsonBody);
            }
            RawResponse response = spec
                    .exchange((request, clientResponse) -> {
                        byte[] bytes = clientResponse.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
                        if (bytes.length > MAX_RESPONSE_BYTES) {
                            throw new SpringLensException(ErrorCodes.ACTUATOR_RESPONSE_TOO_LARGE,
                                    "Actuator response exceeds " + MAX_RESPONSE_BYTES + " bytes.",
                                    "Use filter parameters or reduce the exposed data.");
                        }
                        MediaType contentType = clientResponse.getHeaders().getContentType();
                        return new RawResponse(clientResponse.getStatusCode().value(),
                                new String(bytes, StandardCharsets.UTF_8),
                                contentType == null ? null : contentType.toString());
                    });
            return response == null ? new RawResponse(0, "", null) : response;
        }
        catch (SpringLensException ex) {
            throw ex;
        }
        catch (RestClientException ex) {
            String reason = TransportErrors.describe(ex);
            log.debug("Actuator call {} {} failed: {}", method, uri.getPath(), reason);
            throw new SpringLensException(ErrorCodes.TARGET_UNREACHABLE,
                    "Cannot reach the Actuator endpoint at " + properties.normalizedActuatorBaseUrl() + " (" + reason + ").",
                    "Check that the target application is running and that SPRINGLENS_ACTUATOR_BASE_URL is correct.");
        }
    }

    private URI buildActuatorUri(String endpointPath) {
        String base = properties.normalizedActuatorBaseUrl();
        guard.validateHttpUri(base, "SPRINGLENS_ACTUATOR_BASE_URL");
        return guard.validateHttpUri(base + endpointPath, "Actuator request URL");
    }

    private boolean usesOAuth2Bearer() {
        return properties.getOauth2().isEnabled() && properties.getOauth2().isApplyToActuator();
    }

    private String resolveBearerToken() {
        if (tokenProvider == null) {
            throw new SpringLensException(ErrorCodes.OAUTH2_CONFIGURATION_ERROR,
                    "OAuth2 is enabled for Actuator but no access token provider is configured.",
                    "Restart SpringLens with the OAuth2 Spring beans enabled or disable SPRINGLENS_OAUTH2_APPLY_TO_ACTUATOR.");
        }
        String token = tokenProvider.accessToken();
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

    private SpringLensException mapError(String method, String path, RawResponse response, boolean loggerEndpoint) {
        int status = response.status();
        if (status == 401 || status == 403) {
            String hint = usesOAuth2Bearer()
                    ? "The Actuator endpoint rejected the OAuth2 access token (HTTP " + status + "). Check scopes, "
                            + "audience and issuer acceptance for Actuator, or disable SPRINGLENS_OAUTH2_APPLY_TO_ACTUATOR."
                    : SECURITY_HINT;
            return new SpringLensException(ErrorCodes.ACTUATOR_ACCESS_DENIED,
                    "Actuator refused " + method + " " + path + " with HTTP " + status + ".", hint);
        }
        if (status == 404) {
            if (loggerEndpoint) {
                return new SpringLensException(ErrorCodes.LOGGER_NOT_FOUND,
                        "Logger endpoint '" + path + "' was not found (HTTP 404).",
                        "Check the logger name and expose the loggers endpoint: " + EXPOSE_HINT);
            }
            return new SpringLensException(ErrorCodes.ACTUATOR_ENDPOINT_NOT_FOUND,
                    "Actuator endpoint '" + path + "' was not found (HTTP 404).", EXPOSE_HINT);
        }
        String snippet = SecretMasker.maskText(response.body() == null ? "" : response.body().trim());
        if (snippet.length() > MAX_SNIPPET_CHARS) {
            snippet = snippet.substring(0, MAX_SNIPPET_CHARS);
        }
        String message = "Actuator " + method + " " + path + " failed with HTTP " + status
                + (snippet.isEmpty() ? "." : ": " + snippet);
        return new SpringLensException(ErrorCodes.ACTUATOR_HTTP_ERROR, message,
                "Check the target application logs and its Actuator configuration (" + EXPOSE_HINT + ")");
    }

    /**
     * Encodes a logger name as a URL path segment (spaces become {@code %20} and
     * not {@code +}). Dots and {@code $} are preserved by encoding.
     *
     * @param loggerName logger name
     * @return the encoded segment
     */
    public static String encodeLoggerName(String loggerName) {
        // URLEncoder converts spaces to '+'; %20 is safer in a path segment.
        return URLEncoder.encode(loggerName, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String normalizedLevel(JsonNode node) {
        String value = JsonNodes.textOrNull(node);
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
}
