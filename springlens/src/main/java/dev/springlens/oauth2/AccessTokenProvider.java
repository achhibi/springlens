package dev.springlens.oauth2;

import dev.springlens.SpringLensException;

/**
 * Supplies a short-lived OAuth2 access token to the HTTP clients.
 *
 * <p>Implementations must never log or return the token anywhere except through
 * {@link #accessToken()}. They may block while the user completes a browser login or while the
 * token is refreshed, so callers should invoke this method before taking locks or applying side
 * effects.</p>
 */
@FunctionalInterface
public interface AccessTokenProvider {

    /**
     * Returns a valid bearer access token, opening the browser or refreshing the token as needed.
     *
     * @return a non-blank access token, never logged or returned to the MCP client
     * @throws SpringLensException with an {@code OAUTH2_*} code if authentication fails
     */
    String accessToken();
}
