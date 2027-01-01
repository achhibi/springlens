package dev.springlens.oauth2;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Default browser launcher: uses {@link Desktop#browse(URI)} when available and otherwise falls
 * back to the platform command ({@code xdg-open}, {@code open} or {@code rundll32}).
 *
 * <p>Child process streams are redirected to discard so the browser launcher can never pollute
 * {@code stdout} (reserved for MCP JSON-RPC) or {@code stderr}.</p>
 */
public class DesktopBrowserLauncher implements BrowserLauncher {

    /** Maximum time to wait for the fallback command to report an immediate startup failure. */
    private static final long FALLBACK_WAIT_SECONDS = 2;

    /**
     * Creates a desktop browser launcher.
     */
    public DesktopBrowserLauncher() {
    }

    @Override
    public void open(URI authorizationUri) throws Exception {
        if (Desktop.isDesktopSupported()) {
            Desktop desktop = Desktop.getDesktop();
            if (desktop.isSupported(Desktop.Action.BROWSE)) {
                desktop.browse(authorizationUri);
                return;
            }
        }
        List<String> command = fallbackCommand(authorizationUri.toString(), System.getProperty("os.name", ""));
        Process process = new ProcessBuilder(command)
                .redirectInput(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        if (process.waitFor(FALLBACK_WAIT_SECONDS, TimeUnit.SECONDS) && process.exitValue() != 0) {
            throw new IOException("Browser launcher exited with status " + process.exitValue());
        }
    }

    private static List<String> fallbackCommand(String url, String osName) {
        String lower = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (lower.contains("mac")) {
            return List.of("open", url);
        }
        if (lower.contains("win")) {
            return List.of("rundll32", "url.dll,FileProtocolHandler", url);
        }
        return List.of("xdg-open", url);
    }
}
