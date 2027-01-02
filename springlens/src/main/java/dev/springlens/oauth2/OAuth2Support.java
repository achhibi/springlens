package dev.springlens.oauth2;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties.OAuth2;
import dev.springlens.security.LocalhostGuard;

/**
 * Validation helpers shared by startup configuration checks and the runtime OAuth2 client.
 */
public final class OAuth2Support {

    private OAuth2Support() {
    }

    /**
     * Validates the OAuth2 configuration when OAuth2 is enabled. Does nothing when disabled.
     *
     * <p>Authorization and token endpoints follow the same local-scope policy as the target
     * application. In addition, plaintext HTTP is accepted only for loopback hosts
     * ({@code localhost} and {@code 127.0.0.1}); remote OAuth2 endpoints must use HTTPS so that
     * authorization codes, PKCE verifiers, refresh tokens and optional client secrets never
     * travel in clear text. The redirect URI must always be an explicit loopback HTTP URI on
     * {@code 127.0.0.1} because it is bound by the local callback listener.</p>
     *
     * @param oauth2 OAuth2 configuration
     * @param guard local-scope guard used for authorization and token endpoints
     * @throws SpringLensException code {@link ErrorCodes#OAUTH2_CONFIGURATION_ERROR} for missing or
     *         invalid fields, or a {@link LocalhostGuard} code for a forbidden endpoint URL
     */
    public static void validateConfiguration(OAuth2 oauth2, LocalhostGuard guard) {
        if (oauth2 == null || !oauth2.isEnabled()) {
            return;
        }
        if (isBlank(oauth2.getAuthorizationUri())) {
            throw configurationError("SPRINGLENS_OAUTH2_AUTHORIZATION_URI is required when OAuth2 is enabled.");
        }
        if (isBlank(oauth2.getTokenUri())) {
            throw configurationError("SPRINGLENS_OAUTH2_TOKEN_URI is required when OAuth2 is enabled.");
        }
        if (isBlank(oauth2.getClientId())) {
            throw configurationError("SPRINGLENS_OAUTH2_CLIENT_ID is required when OAuth2 is enabled.");
        }
        if (containsControl(oauth2.getClientId())) {
            throw configurationError("SPRINGLENS_OAUTH2_CLIENT_ID must not contain control characters.");
        }
        if (oauth2.getScopes() != null && containsControl(oauth2.getScopes())) {
            throw configurationError("SPRINGLENS_OAUTH2_SCOPES must not contain control characters.");
        }
        Duration timeout = oauth2.getAuthorizationTimeout();
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw configurationError("SPRINGLENS_OAUTH2_AUTHORIZATION_TIMEOUT must be a positive duration.");
        }
        validateEndpointUri(guard, oauth2.getAuthorizationUri(), "SPRINGLENS_OAUTH2_AUTHORIZATION_URI");
        validateEndpointUri(guard, oauth2.getTokenUri(), "SPRINGLENS_OAUTH2_TOKEN_URI");
        validateRedirectUri(oauth2);
    }

    /**
     * Validates an OAuth2 authorization or token endpoint against the local-scope policy and
     * rejects plaintext HTTP for non-loopback hosts.
     *
     * <p>HTTP is kept for loopback development identity providers ({@code localhost} and
     * {@code 127.0.0.1}) only. Any remote endpoint must use HTTPS, even when
     * {@code SPRINGLENS_ALLOW_NON_LOCALHOST=true} lifts the local-scope restriction.</p>
     *
     * @param guard local-scope guard
     * @param url endpoint URL
     * @param label readable configuration key used in error messages
     * @return the parsed endpoint URI
     * @throws SpringLensException code {@link ErrorCodes#OAUTH2_CONFIGURATION_ERROR} for a remote
     *         HTTP endpoint, or a {@link LocalhostGuard} code for a forbidden URL
     */
    public static URI validateEndpointUri(LocalhostGuard guard, String url, String label) {
        URI uri = guard.validateHttpUri(url, label);
        if ("http".equalsIgnoreCase(uri.getScheme()) && !LocalhostGuard.isLocalHostName(uri.getHost())) {
            throw new SpringLensException(ErrorCodes.OAUTH2_CONFIGURATION_ERROR,
                    label + " must use https for non-local OAuth2 endpoints (plaintext http is only allowed for "
                            + "localhost and 127.0.0.1).",
                    "Use an https:// URL for remote OAuth2 endpoints, or point to a loopback endpoint on localhost "
                            + "or 127.0.0.1.");
        }
        return uri;
    }

    /**
     * Parses and validates the loopback redirect URI.
     *
     * <p>Only {@code http://127.0.0.1:<port>/<path>} is accepted, without user info, query or
     * fragment, so the callback cannot be redirected to another host or confused with another
     * endpoint.</p>
     *
     * @param oauth2 OAuth2 configuration
     * @return the parsed loopback redirect URI
     * @throws SpringLensException code {@link ErrorCodes#OAUTH2_CONFIGURATION_ERROR} if the URI is
     *         not a valid loopback redirect URI
     */
    public static URI validateRedirectUri(OAuth2 oauth2) {
        String raw = oauth2 == null ? null : oauth2.getRedirectUri();
        if (isBlank(raw)) {
            throw configurationError("SPRINGLENS_OAUTH2_REDIRECT_URI is required when OAuth2 is enabled.");
        }
        URI uri;
        try {
            uri = new URI(raw.trim());
        }
        catch (URISyntaxException ex) {
            throw configurationError("SPRINGLENS_OAUTH2_REDIRECT_URI is not a valid URL.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http")) {
            throw configurationError("SPRINGLENS_OAUTH2_REDIRECT_URI must use http on 127.0.0.1.");
        }
        if (!"127.0.0.1".equals(uri.getHost())) {
            throw configurationError("SPRINGLENS_OAUTH2_REDIRECT_URI must use the loopback host 127.0.0.1.");
        }
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw configurationError(
                    "SPRINGLENS_OAUTH2_REDIRECT_URI must not contain credentials, a query string or a fragment.");
        }
        int port = uri.getPort();
        if (port < 1 || port > 65535) {
            throw configurationError("SPRINGLENS_OAUTH2_REDIRECT_URI must specify an explicit port between 1 and 65535.");
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty() || !path.startsWith("/")) {
            throw configurationError("SPRINGLENS_OAUTH2_REDIRECT_URI must contain a path starting with '/'.");
        }
        return uri;
    }

    /**
     * Indicates whether a string contains a control character.
     *
     * @param value value to inspect, possibly {@code null}
     * @return {@code true} if a character below {@code 0x20} or {@code 0x7f} is present
     */
    static boolean containsControl(String value) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static SpringLensException configurationError(String message) {
        return new SpringLensException(ErrorCodes.OAUTH2_CONFIGURATION_ERROR, message,
                "Configure springlens.oauth2.* (SPRINGLENS_OAUTH2_*) for your Keycloak client, or disable OAuth2.");
    }
}
