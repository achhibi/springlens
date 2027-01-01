package dev.springlens.oauth2;

import java.net.URI;

/**
 * Opens an authorization URL in the user's system browser.
 *
 * <p>The interface allows tests to simulate the browser without launching a desktop
 * application. Implementations must not write to {@code stdout}, which is reserved for MCP
 * JSON-RPC.</p>
 */
@FunctionalInterface
public interface BrowserLauncher {

    /**
     * Opens the given authorization URL in a browser.
     *
     * @param authorizationUri authorization endpoint URL including PKCE and state parameters
     * @throws Exception if no browser could be launched
     */
    void open(URI authorizationUri) throws Exception;
}
