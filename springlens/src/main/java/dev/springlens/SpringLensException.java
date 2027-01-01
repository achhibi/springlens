package dev.springlens;

/**
 * SpringLens business exception carrying a stable error code, a factual message, and an optional
 * action hint.
 *
 * <p>The code always comes from {@link ErrorCodes}. {@code ToolResults} serializes the exception
 * to {@code {"error":"CODE","message":"...","hint":"..."}} for the MCP client. The message and
 * hint must never contain secrets (passwords, tokens, cookies, raw headers).</p>
 */
public class SpringLensException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;
    private final String hint;

    /**
     * Creates an exception without an action hint.
     *
     * @param code stable error code (see {@link ErrorCodes})
     * @param message factual message for the MCP client
     */
    public SpringLensException(String code, String message) {
        this(code, message, null);
    }

    /**
     * Creates an exception with an action hint.
     *
     * @param code stable error code (see {@link ErrorCodes})
     * @param message factual message for the MCP client
     * @param hint optional action hint, or {@code null}
     */
    public SpringLensException(String code, String message, String hint) {
        super(message);
        this.code = code;
        this.hint = hint;
    }

    /**
     * Creates an exception with an action hint and a root cause.
     *
     * @param code stable error code (see {@link ErrorCodes})
     * @param message factual message for the MCP client
     * @param hint optional action hint, or {@code null}
     * @param cause root cause (logged server-side, never exposed to client)
     */
    public SpringLensException(String code, String message, String hint, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.hint = hint;
    }

    /**
     * Returns the stable error code.
     *
     * @return the error code (e.g. {@code INVALID_SQL})
     */
    public String getCode() {
        return code;
    }

    /**
     * Returns the action hint if present.
     *
     * @return the action hint, or {@code null} if none was provided
     */
    public String getHint() {
        return hint;
    }
}
