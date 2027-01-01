package dev.springlens;

/**
 * Central catalog of stable error codes returned by SpringLens.
 *
 * <p>These codes are part of the public MCP tool contract: they appear in the {@code error} field
 * of JSON responses (see {@link dev.springlens.tools.ToolResults}) and in {@link SpringLensException}.
 * Never rename an existing code without updating the documentation ({@code docs/TOOLS.md}) and the tests.</p>
 *
 * <p>Business classes reference these constants rather than literals to avoid typos and maintain
 * an exhaustive list of possible errors.</p>
 */
public final class ErrorCodes {

    private ErrorCodes() {
    }

    // ------------------------------------------------------------------ Generic Errors

    /** Unexpected internal error (details logged to stderr, never returned). */
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";
    /** Fallback code when {@code ToolResults.errorJson} is called without a code. */
    public static final String ERROR = "ERROR";

    // ------------------------------------------------------- Tool Input Validation

    /** Unknown section for {@code inspect_spring_context}. */
    public static final String INVALID_SECTION = "INVALID_SECTION";
    /** Inspection filter too long. */
    public static final String FILTER_TOO_LONG = "FILTER_TOO_LONG";
    /** Argument outside accepted values or bounds (order, duration, limit, tags...). */
    public static final String INVALID_ARGUMENT = "INVALID_ARGUMENT";
    /** Invalid minimal level for {@code trace_endpoint_logs}. */
    public static final String INVALID_LEVEL_FILTER = "INVALID_LEVEL_FILTER";

    // -------------------------------------------------------------- Local Scope and URL

    /** Invalid HTTP(S) URL or forbidden (identifiers, fragment, port...). */
    public static final String INVALID_URL = "INVALID_URL";
    /** Non-localhost HTTP/Actuator target without explicit authorization. */
    public static final String NON_LOCALHOST_BLOCKED = "NON_LOCALHOST_BLOCKED";
    /** Invalid JDBC URL. */
    public static final String INVALID_JDBC_URL = "INVALID_JDBC_URL";
    /** PostgreSQL driver only ({@code jdbc:postgresql:...}) is accepted. */
    public static final String UNSUPPORTED_DB = "UNSUPPORTED_DB";
    /** Forbidden JDBC parameter that could redirect the connection to another host. */
    public static final String FORBIDDEN_JDBC_PARAM = "FORBIDDEN_JDBC_PARAM";
    /** Non-localhost PostgreSQL database without explicit authorization. */
    public static final String NON_LOCALHOST_DB_BLOCKED = "NON_LOCALHOST_DB_BLOCKED";

    // ------------------------------------------------------------- HTTP Calls to Target

    /** Missing or empty HTTP method. */
    public static final String INVALID_HTTP_METHOD = "INVALID_HTTP_METHOD";
    /** Method other than {@code GET}, {@code HEAD}, {@code OPTIONS} and {@code POST}. */
    public static final String METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED";
    /** Invalid target path (empty, absolute, backslash, control characters...). */
    public static final String INVALID_PATH = "INVALID_PATH";
    /** Invalid {@code headersJson} or forbidden header. */
    public static final String INVALID_HEADERS = "INVALID_HEADERS";
    /** Too many headers provided in {@code headersJson}. */
    public static final String TOO_MANY_HEADERS = "TOO_MANY_HEADERS";
    /** Body provided outside {@code POST}. */
    public static final String BODY_NOT_ALLOWED = "BODY_NOT_ALLOWED";
    /** Body larger than 64 Kio. */
    public static final String BODY_TOO_LARGE = "BODY_TOO_LARGE";

    // --------------------------------------------------------------------------- Actuator

    /** Actuator denied access (HTTP 401 or 403). */
    public static final String ACTUATOR_ACCESS_DENIED = "ACTUATOR_ACCESS_DENIED";
    /** Actuator endpoint not exposed or missing (HTTP 404). */
    public static final String ACTUATOR_ENDPOINT_NOT_FOUND = "ACTUATOR_ENDPOINT_NOT_FOUND";
    /** Actuator error response (other HTTP code). */
    public static final String ACTUATOR_HTTP_ERROR = "ACTUATOR_HTTP_ERROR";
    /** Empty or invalid Actuator JSON response. */
    public static final String ACTUATOR_INVALID_RESPONSE = "ACTUATOR_INVALID_RESPONSE";
    /** Actuator response larger than 16 Mio limit. */
    public static final String ACTUATOR_RESPONSE_TOO_LARGE = "ACTUATOR_RESPONSE_TOO_LARGE";
    /** Target application unreachable (transport, connection refused, timeout...). */
    public static final String TARGET_UNREACHABLE = "TARGET_UNREACHABLE";
    /** Unknown logger or unexposed {@code loggers} endpoint. */
    public static final String LOGGER_NOT_FOUND = "LOGGER_NOT_FOUND";
    /** Actuator denied requested log level (HTTP 400). */
    public static final String LOGGER_LEVEL_REJECTED = "LOGGER_LEVEL_REJECTED";
    /** Invalid logger name for {@code debug_burst}. */
    public static final String INVALID_LOGGER_NAME = "INVALID_LOGGER_NAME";
    /** Invalid log level (only {@code DEBUG} and {@code TRACE} are accepted). */
    public static final String INVALID_LOG_LEVEL = "INVALID_LOG_LEVEL";
    /** Unknown Actuator metric (HTTP 404 on {@code /actuator/metrics/{name}}). */
    public static final String METRIC_NOT_FOUND = "METRIC_NOT_FOUND";

    // -------------------------------------------------------------------- OAuth2 Client

    /** OAuth2 is enabled but its configuration is incomplete or invalid. */
    public static final String OAUTH2_CONFIGURATION_ERROR = "OAUTH2_CONFIGURATION_ERROR";
    /** Browser OAuth2 authorization failed (state mismatch, authorization server error, callback). */
    public static final String OAUTH2_AUTHORIZATION_FAILED = "OAUTH2_AUTHORIZATION_FAILED";
    /** The user did not complete OAuth2 authorization before the configured timeout. */
    public static final String OAUTH2_AUTHORIZATION_TIMEOUT = "OAUTH2_AUTHORIZATION_TIMEOUT";
    /** OAuth2 token endpoint rejected a code exchange or refresh, or returned an unusable response. */
    public static final String OAUTH2_TOKEN_ERROR = "OAUTH2_TOKEN_ERROR";

    // --------------------------------------------------------------- Target Log File

    /** {@code SPRINGLENS_LOG_FILE} not configured. */
    public static final String LOG_FILE_NOT_CONFIGURED = "LOG_FILE_NOT_CONFIGURED";
    /** Configured log file does not exist. */
    public static final String LOG_FILE_NOT_FOUND = "LOG_FILE_NOT_FOUND";
    /** Configured path is not a readable file. */
    public static final String LOG_FILE_UNREADABLE = "LOG_FILE_UNREADABLE";
    /** I/O error during reading new log lines. */
    public static final String LOG_READ_FAILED = "LOG_READ_FAILED";

    // -------------------------------------------------------------- SQL and PostgreSQL

    /** SQL empty or containing no instruction. */
    public static final String EMPTY_SQL = "EMPTY_SQL";
    /** SQL exceeding maximum allowed length. */
    public static final String SQL_TOO_LONG = "SQL_TOO_LONG";
    /** Only {@code SELECT} or {@code WITH ... SELECT} instructions are allowed. */
    public static final String ONLY_SELECT_ALLOWED = "ONLY_SELECT_ALLOWED";
    /** Multiple SQL instructions in a single query. */
    public static final String MULTI_STATEMENT_NOT_ALLOWED = "MULTI_STATEMENT_NOT_ALLOWED";
    /** Destructive, write, DDL, transaction or administration keyword forbidden. */
    public static final String FORBIDDEN_SQL_KEYWORD = "FORBIDDEN_SQL_KEYWORD";
    /** Disallowed line locking clause ({@code FOR UPDATE}, {@code FOR SHARE}...). */
    public static final String FORBIDDEN_LOCKING_CLAUSE = "FORBIDDEN_LOCKING_CLAUSE";
    /** Side-effect SQL function forbidden. */
    public static final String FORBIDDEN_SQL_FUNCTION = "FORBIDDEN_SQL_FUNCTION";
    /** SQL syntactically unusable (NUL character, unbalanced parentheses...). */
    public static final String INVALID_SQL = "INVALID_SQL";
    /** {@code SPRINGLENS_DB_URL} not configured. */
    public static final String DB_NOT_CONFIGURED = "DB_NOT_CONFIGURED";
    /** PostgreSQL connection impossible. */
    public static final String DB_UNREACHABLE = "DB_UNREACHABLE";
    /** SQL error returned by Postgrehood or failed JDBC operation. */
    public static final String DB_ERROR = "DB_ERROR";
    /** {@code EXPLAIN} returned no rows. */
    public static final String EXPLAIN_NO_RESULT = "EXPLAIN_NO_RESULT";
    /** Unexpected {@code EXPLAIN} output or unexpected format. */
    public static final String INVALID_EXPLAIN_OUTPUT = "INVALID_EXPLAIN_OUTPUT";
    /** The {@code pg_stat_statements} view is absent or the extension is not loaded. */
    public static final String PG_STAT_STATEMENTS_UNAVAILABLE = "PG_STAT_STATEMENTS_UNAVAILABLE";

    /** Another log-window tool holds the exclusive trace lock and it was not released in time. */
    public static final String TRACE_BUSY = "TRACE_BUSY";

    // -------------------------------------------------------------- PostgreSQL Schema

    /**
     * Warning (not error) emitted by {@code inspect_db_schema} when a foreign key
     * is not covered by a valid, non-partial index whose leading columns match the FK columns.
     */
    public static final String MISSING_FK_INDEX = "MISSING_FK_INDEX";
}
