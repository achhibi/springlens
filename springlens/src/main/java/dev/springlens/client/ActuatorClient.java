package dev.springlens.client;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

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
import dev.springlens.json.JsonNodes;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.security.SecretMasker;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Client Actuator minimaliste : lecture d'endpoints JSON et lecture/écriture des niveaux de
 * loggers. SpringLens ne gère aucune authentification : un endpoint protégé (401/403) produit
 * {@link ErrorCodes#ACTUATOR_ACCESS_DENIED}.
 *
 * <p>Toutes les erreurs sont converties en {@link SpringLensException} avec un code stable et une
 * piste d'action. Les réponses dépassant 16 Mio sont refusées, les extraits d'erreur sont masqués
 * et tronqués, et chaque URL est revalidée par {@link LocalhostGuard} avant l'appel.</p>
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
            "The Actuator endpoint appears to be secured. SpringLens does not handle Actuator authentication; "
                    + "allow local access to /actuator/** or front the target with a gateway that adds credentials.";

    private final RestClient restClient;
    private final LocalhostGuard guard;
    private final SpringLensProperties properties;
    private final JsonMapper jsonMapper;

    /**
     * Crée le client Actuator.
     *
     * @param restClient {@code RestClient} configuré sans redirection et avec timeouts
     * @param guard garde de périmètre local appliquée à chaque URL
     * @param properties configuration SpringLens (URL de base Actuator)
     * @param jsonMapper mapper Jackson pour analyser les réponses JSON
     */
    public ActuatorClient(RestClient restClient, LocalhostGuard guard, SpringLensProperties properties,
            JsonMapper jsonMapper) {
        this.restClient = restClient;
        this.guard = guard;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
    }

    private record RawResponse(int status, String body, String contentType) {
    }

    /**
     * Lit un endpoint Actuator (par exemple {@code /beans}) et retourne l'arbre JSON analysé.
     *
     * @param endpointPath chemin relatif de l'endpoint, commençant par {@code /}
     * @return l'arbre JSON de la réponse, jamais {@code null}
     * @throws SpringLensException codes {@link ErrorCodes#ACTUATOR_INVALID_RESPONSE} (réponse vide
     *         ou JSON invalide), {@link ErrorCodes#ACTUATOR_RESPONSE_TOO_LARGE},
     *         {@link ErrorCodes#ACTUATOR_ACCESS_DENIED}, {@link ErrorCodes#ACTUATOR_ENDPOINT_NOT_FOUND},
     *         {@link ErrorCodes#ACTUATOR_HTTP_ERROR}, {@link ErrorCodes#TARGET_UNREACHABLE} ou une
     *         erreur de {@link LocalhostGuard}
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
     * Lit les niveaux configuré et effectif d'un logger.
     *
     * @param loggerName nom du logger (par exemple {@code com.example.OrderService})
     * @return la paire de niveaux ; {@code configuredLevel} vaut {@code null} si le logger hérite
     *         de son niveau
     * @throws SpringLensException code {@link ErrorCodes#LOGGER_NOT_FOUND} (HTTP 404) ou une
     *         erreur Actuator générique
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
     * Définit (ou efface, quand {@code level} est {@code null}) le niveau configuré d'un logger.
     * Le {@code POST /actuator/loggers/{name}} de Spring Boot accepte
     * {@code {"configuredLevel": null}} pour retirer la surcharge et restaurer l'héritage.
     *
     * @param loggerName nom du logger à modifier
     * @param level nouveau niveau ({@code TRACE}, {@code DEBUG}, {@code INFO}, {@code WARN},
     *        {@code ERROR}, {@code FATAL}, {@code OFF}) ou {@code null} pour effacer
     * @throws SpringLensException code {@link ErrorCodes#LOGGER_LEVEL_REJECTED} (HTTP 400),
     *         {@link ErrorCodes#LOGGER_NOT_FOUND} ou une erreur Actuator générique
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

    private RawResponse send(HttpMethod method, URI uri, String jsonBody) {
        try {
            RestClient.RequestBodySpec spec = restClient.method(method).uri(uri).accept(MediaType.APPLICATION_JSON);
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

    private SpringLensException mapError(String method, String path, RawResponse response, boolean loggerEndpoint) {
        int status = response.status();
        if (status == 401 || status == 403) {
            return new SpringLensException(ErrorCodes.ACTUATOR_ACCESS_DENIED,
                    "Actuator refused " + method + " " + path + " with HTTP " + status + ".", SECURITY_HINT);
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
     * Encode un nom de logger comme segment de chemin URL (les espaces deviennent {@code %20} et
     * non {@code +}). Les points et {@code $} sont conservés par l'encodage.
     *
     * @param loggerName nom du logger
     * @return le segment encodé
     */
    public static String encodeLoggerName(String loggerName) {
        // URLEncoder transforme les espaces en '+' ; %20 est plus sûr dans un segment de chemin.
        return URLEncoder.encode(loggerName, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String normalizedLevel(JsonNode node) {
        String value = JsonNodes.textOrNull(node);
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
}
