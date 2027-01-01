# SpringLens Security

SpringLens is a **local** diagnostic tool for a developer inspecting their own Spring Boot application and development
PostgreSQL database. Its attack surface is deliberately reduced: no listen port, no authentication, no database writes,
limited network scope to the local machine and systematic secret masking. This document describes the threat model,
the guards, their implementation and their limits.

## 1. Threat Model

### Assets to Protect

- **Target PostgreSQL database**: no writes, no DDL, no durable row locks.
- **Target application**: no state modifications outside logger level, always restored.
- **Secrets** (passwords, tokens, cookies, keys, credentials) present in `/actuator/env`, headers, HTTP responses,
  logs or error messages.
- **MCP stream integrity**: `stdout` must remain exclusively JSON-RPC.
- **Host machine**: SpringLens must not become a proxy to arbitrary hosts (SSRF) nor execute model-provided SQL outside a
  read-only `SELECT`.

### Considered Threats

| Threat | SpringLens Response |
|---|---|
| Model or MCP client provides malicious URL/SQL query | Strict validation (`LocalhostGuard`, `ReadOnlySqlValidator`, `HeadersParser`, `TargetHttpClient.prepare`). |
| Compromised or misconfigured target application redirects SpringLens to another host | Redirects never followed (`Redirect.NEVER`), URL re-validated on every call, simple concatenation without `URI.resolve`, forbidden JDBC host parameters. |
| A secret leaks in a tool response | `SecretMasker` applied before filtering/projection (Actuator, previews, logs, errors), headers never returned. |
| A `SELECT` triggers a write via a PostgreSQL function | Dangerous function list + `readOnly=true` transaction + systematic `rollback()`. |
| A temporary logger level remains modified after a failure | Armed restoration before the `POST` and executed in `finally`, verified by `GET` with retry. |
| Application logs corrupt the MCP protocol | Single `STDERR` appender, Spring banner and ANSI colors disabled, no direct `System.out` writes. |
| A filter allows guessing a masked secret | Masking **before** filtering: the masked value is identical for all sensitive keys.

### Out of Scope

- SpringLens **does not handle authentication**: it does not bypass Spring Security. A protected endpoint returns
  `ACTUATOR_ACCESS_DENIED`; the user must authorize local access or place a proxy in front of the target.
- SpringLens does not protect against a malicious local user who already controls the process environment variables
  or the target application's log file.
- SpringLens does not guarantee isolation w.r.t. concurrent traffic on the target application (the log file is shared);
  it only serializes its own `trace_endpoint_sql`, `debug_burst`, `trace_endpoint_logs` and `diagnose_endpoint` operations.
- `SPRINGLENS_ALLOW_NON_LOCALHOST=true` voluntarily disables the host guard: this choice is explicit and assumed.

## 2. The Four Fundamental Guardrails

### 2.1 Strict Local Scope

**Implementation**: `LocalhostGuard`, `StartupSecurityValidator`, `HttpClientConfig`, `TargetHttpClient`,
`ActuatorClient`, `ReadOnlyJdbcExecutor`.

- Default allowed hosts: only `localhost` and `127.0.0.1`, a single host (no list).
- `SPRINGLENS_ALLOW_NON_LOCALHOST` is stored as `String`: only the literal value `true` (case-insensitive, leading/trailing
  whitespace tolerated) lifts the guard; `1`, `yes`, `on`, `TRUE!` remain blocked.
- HTTP(S) URLs: `http` or `https` scheme only, no credentials (`user:pass@host`), no fragment, valid host and port.
  Codes: `INVALID_URL`, `NON_LOCALHOST_BLOCKED`.
- JDBC URLs: `jdbc:postgresql:` schema only (`UNSUPPORTED_DB`), no control characters, no fragment, no multi-hosts
  (`a,b`), port 1-65535. Query parameters forbidden (normalized to lowercase without `_` or `-`): `host`,
  `pghost`, `hosts`, `multihost`, `loadbalancehosts`, `targetservertype` (`FORBIDDEN_JDBC_PARAM`).
  Codes: `INVALID_JDBC_URL`, `NON_LOCALHOST_DB_BLOCKED`.
- **Defense in depth**: validation occurs at startup (`StartupSecurityValidator` fails and the Spring context starts) **and**
  on every HTTP/JDBC call. Even with `SPRINGLENS_ALLOW_NON_LOCALHOST=true`, URLs with identifiers, fragments,
  multi-hosts or forbidden host parameters remain refused.
- The JDK HTTP client is configured with `HttpClient.Redirect.NEVER`; `RestClient` uses `JdkClientHttpRequestFactory`
  with 3 s (connection) / 30 s (read) timeouts, in HTTP/1.1. Final URLs are constructed by simple concatenation of the
  validated base and validated path (never `URI.resolve`), then re-validated by `LocalhostGuard`.

### 2.2 Secret Masking (`***MASKED***`)

**Implementation**: `SecretMasker`.

- **Sensitive keys**: any key or header containing, case-insensitively, one of the keywords `password`, `secret`,
  `token`, `key`, `credential`, `auth`, `jwt`, `cookie`. The test is intentionally a substring test: it may mask too
  much, but never too little. Integer values are replaced by `***MASKED***`, including a `{value, origin}` object in
  `/actuator/env`.
- **Free text** (`maskText`): identifiers in a URL (`scheme://user:pass@host`), `Bearer`/`Basic` schemes, and
  `key=value` / `key: value` pairs (including JSON) for sensitive keywords and `authorization`,
  `proxy-authorization`, `cookie`, `set-cookie`, `api_key`, `access_key`, `client_secret`, etc. JSON quotes are preserved.
- **JSON trees** (`maskNode`): deep copy where sensitive keys are replaced by `***MASKED***` and where **all text values**
  (strings, including in nested objects and arrays) are cleaned by `maskText`. The input node is never modified.
- **Application points**:
  - `ContextInspectionService`: `maskNode` on the entire Actuator payload **before** projection and filtering, so a filter
    cannot reveal the presence of a secret; `EnvProjector` re-masks by key and by text of the source, `origin`, displayed
    value and composite values **before** filtering and output.
  - `ResponsePreviewReader`: masking **before** truncation to 1 024 characters, so a secret is never cut into an unmasked
    fragment; binary responses are replaced by `[binary response omitted]`.
  - `BurstDebugService`: each captured log line is then truncated to 2 000 characters; error fields `restoreError`,
    `message` and `hint` are also masked by `maskText`.
  - `EndpointTraceService` / `BurstDebugService` / `EndpointLogTraceService` / `EndpointDiagnosisService`: the returned path
    is masked; in the last two, timestamp, logger, message, stack lines, `rootCause` and `rootCauses` summaries are masked
    then truncated (2 000 / 500 / 300 characters).
  - `ActuatorMetricsService`: `maskNode` on `/actuator/metrics`, then name, description, tags, measurements, available
    tags and values masking; a tag whose name is sensitive is worth `***MASKED***`.
  - `ThreadDumpService`: `maskNode` on `/actuator/threaddump`, then name, lock, owner and frame text masked/truncated to
    300 characters.
  - `LoggersInspectionService`: only logger names are masked and truncated to 300 characters; the raw tree is **not**
    voluntarily passed to `maskNode` (a logger name containing `token` would otherwise have its entire descriptor replaced
    by `***MASKED***`).
  - `SetupDiagnosisService`: `message` and `hint` of controls masked by `maskText`.
  - `IndexSuggestionService`: `sql` and `reason` masked (`reason` is then truncated to 400 characters).
  - `TopQueriesService`: queries normalized then masked and truncated to 2 000 characters.
  - `DbStatsService`: schema, table and index names masked and truncated to 200 characters.
  - `DbActivityService`: session metadata (database, user, application, client address, state, wait events, lock types and
    modes) masked then truncated to 100/200 characters. **Assumed exception**: the normalized SQL (literals → `?`) is not
    re-passed through `maskText`, because masking would turn e.g. `token = ?` into a key/value pair and destroy the
    placeholders; no literal value survives after normalization.
  - `ActuatorClient` / `ReadOnlyJdbcExecutor`: masked and truncated error extracts (300/500 characters).
- **Request and response headers are never returned to the MCP client or logged**. `HeadersParser` never includes a header
  value in its error messages, and `TargetHttpClient.PreparedRequest.toString()` displays only the number of headers.
- `SecretMasker` never modifies its inputs (deep copies for JSON trees).

### 2.3 Strictly Read-Only SQL

**Implementation**: `SqlLexer`, `ReadOnlySqlValidator`, `ReadOnlyJdbcExecutor`.

**Validation** (for `explain_sql_query`, `suggest_indexes`):

- Maximum 100 000 character length (`SQL_TOO_LONG`), NUL character refused (`INVALID_SQL`);
- Exactly one instruction: a trailing semicolon is tolerated, any other semicolon is refused
  (`MULTI_STATEMENT_NOT_ALLOWED`);
- First instruction `SELECT` or `WITH`, and for `WITH`, mandatory presence of a top-level `SELECT` (`ONLY_SELECT_ALLOWED`);
- Balanced parentheses (`INVALID_SQL`);
- Disallowed keywords (`FORBIDDEN_SQL_KEYWORD`): `insert`, `update`, `delete`, `drop`, `alter`, `truncate`, `grant`,
  `call`, `revoke`, `create`, `merge`, `copy`, `vacuum`, `reindex`, `cluster`, `refresh`, `do`, `lock`, `begin`,
  `commit`, `rollback`, `savepoint`, `release`, `prepare`, `execute`, `deallocate`, `discard`, `listen`, `notify`,
  `unlisten`, `checkpoint`, `import`, `into` (`SELECT INTO` included);
- Disallowed lock clauses (`FOR UPDATE`, `FOR SHARE`, `FOR NO KEY UPDATE`, `FOR KEY SHARE`) → `FORBIDDEN_LOCKING_CLAUSE`;
- Disallowed side-effect functions (`FORBIDDEN_SQL_FUNCTION`): `nextval`, `setval`, `pg_terminate_backend`,
  `pg_cancel_backend`, `pg_reload_conf`, `pg_rotate_logfile`, `pg_switch_wal`, `pg_create_restore_point`,
  `pg_start_backup`, `pg_stop_backup`, `pg_stat_reset*`, `lo_import`, `lo_export`, `lo_unlink`, `dblink`,
  `dblink_exec`, `pg_read_file`, `pg_read_binary_file`, `pg_ls_dir`, `pg_file_write`, `pg_file_rename`,
  `pg_file_unlink`, `pg_advisory_lock`, `pg_advisory_xact_lock`, `pg_advisory_lock_shared`,
  `pg_advisory_xact_lock_shared`, `pg_try_advisory_lock`, `pg_try_advisory_xact_lock`, `pg_try_advisory_lock_shared`,
  `pg_try_advisory_xact_lock_shared`, `pg_sleep`, `pg_sleep_for`, `pg_sleep_until`, `set_config`;
  qualified forms (`pg_catalog.pg_sleep(...)`) and double-quoted forms are also refused, while the name of a function
  located in a string, a comment or a quoted identifier that is not called is ignored.

- `SqlLexer` ignores comments (`--`, `/* ... */` nested), simple strings (including `E'...'` and doubled quotes),
  dollar-sign strings (`$$...$$`, `$tag$...$tag$`), double-quoted identifiers and numeric literals: a keyword in a
  string or comment is not interpreted as an SQL token.

**Execution** (used by `explain_sql_query`, `suggest_indexes`, `inspect_db_schema`, `inspect_db_activity`,
`inspect_db_stats`, `inspect_top_queries` and `diagnose_setup` probes):

```
new connection (DriverManager, no pool)
  -> LocalhostGuard.validateJdbcUrl(url) re-validated
  -> connection.setReadOnly(true)
  -> connection.setAutoCommit(false)
  -> execution (30 s statement timeout)
  -> finally: rollback()  // unconditional, even on error
  -> finally: close()
```

- No query is constructed by user input concatenation: `inspect_db_schema` executes five fixed catalogue queries,
  `inspect_db_activity` and `inspect_db_stats` two fixed queries each, `inspect_top_queries` one fixed query and
  `diagnose_setup` two fixed queries (`SELECT 1` and `SELECT to_regclass('pg_stat_statements') IS NOT NULL`);
  filters and bounds are applied in Java. `explain_sql_query` and `suggest_indexes` prefix the validated SQL with
  `EXPLAIN (...)`; `suggest_indexes` also loads the schema snapshot via `SchemaSnapshotLoader` (five fixed queries).
  No tool executes DDL.
- `SQLException` errors are described with `SQLState` + message, masked and truncated to 500 characters;
  `ReadOnlyJdbcExecutor` keeps the original exception as cause of the `SpringLensException` (including the
  `SQLException` with its `SQLState`), allowing `TopQueriesService` to detect `42P01`/`55000` without depending on
  error message text.
- **Recommended defense in depth**: use a PostgreSQL `SELECT-only` role (see `README.md`).

### 2.4 Guaranteed Log Level Restoration

**Implementation**: `BurstDebugService`.

- Target logger limited to `DEBUG` or `TRACE` (`INVALID_LOG_LEVEL`); name validated (≤ 255 characters, no spaces,
  control characters, `/`, `\`, `?`, `#, `%`).
- Sequence: complete validation (including `TargetHttpClient.prepare`) → exclusive lock → `getLoggerLevels` →
  `restoreArmed = true` → `setLoggerLevel` → snapshot → target call → read new lines → `finally`: restoration + verification.
- Restoration returns the **exact original** `configuredLevel` (including `null` for an inherited logger), verified by
  `GET /actuator/loggers/{name}` and retried once (2 max attempts).
- A definitive failure is logged as `ERROR` on `stderr` with the logger name, original level and last error (masked),
  and returned via `levelRestored=false`, `restoreAttempts` and `restoreError` (masked) without masking other results.
- `TraceCoordinator` (fair lock, release in `finally`) serializes `trace_endpoint_sql`, `debug_burst`,
  `trace_endpoint_logs` and `diagnose_endpoint` so that log file reading windows and a temporary logger level modification
  are not disturbed by another SpringLens operation.

## 3. Other Protections

- **HTTP methods**: only `GET`, `HEAD`, `OPTIONS`, `POST` (`METHOD_NOT_ALLOWED`). Never `PUT`, `PATCH`, `DELETE`,
  `TRACE`, `CONNECT`.
- **Request body**: `POST` only, ≤ 64 Kio UTF-8.
- **Path**: relative, starts with single `/`, no backslash or control characters.
- **Headers**: ≤ 50 headers, value ≤ 8 192 characters, JSON ≤ 32 768 characters, valid HTTP header names,
  case-insensitive duplicates forbidden, client-prohibited headers (`Host`, `Connection`,
  `Content-Length`, `Expect`, `Upgrade`, `Transfer-Encoding`, `Proxy-Connection`) forbidden; any control character in a
  value (`< 0x20` or `0x7f`, including tabulation) is refused (`INVALID_HEADERS`).
- **Actuator responses**: 16 Mio cap (`ACTUATOR_RESPONSE_TOO_LARGE`).
- **Target responses**: preview limited to 4 096 bytes read and 1 024 characters after masking; binaries omitted.
- **Logging**: SLF4J only, never `printStackTrace()` nor `System.out`. Header values, passwords and sensitive contents are
  never logged.
- **Unexpected errors**: `ToolResults` logs the trace on `stderr` and returns only a generic `INTERNAL_ERROR`.
- **Inspection tools**: `inspect_actuator_metrics`, `inspect_threads`, `inspect_loggers`, `inspect_db_activity`,
  `inspect_db_stats` and `inspect_top_queries` execute only fixed read-only queries; `suggest_indexes` executes only
  the `EXPLAIN` of a `ReadOnlySqlValidator`-validated SQL and fixed schema snapshot queries, without generating or
  executing DDL. `trace_endpoint_logs` and `diagnose_endpoint` limit HTTP methods to authorized values, validate all
  their arguments before any log file reading, and `diagnose_endpoint` only opens the log file if `includeSql` or
  `includeLogs` is true. Log window caps remain applied by `LogTailService`.
- **`stdout`**: `logback-spring.xml` declares only a `STDERR` appender with `NopStatusListener`; Spring banner and
  ANSI colors are disabled in `application.yml`.
- **Error unexpected**: `ToolResults` logs the trace on `stderr` and returns only a generic `INTERNAL_ERROR`.

## 4. Error Code Catalogue

All codes are defined in `dev.springlens.ErrorCodes`. Never rename a code without updating
`docs/TOOLS.md`, `README.md` and the tests.

| Code | Meaning | Guard / Component |
|---|---|---|
| `INTERNAL_ERROR` | Unexpected exception (details only on `stderr`). | `ToolResults` |
| `ERROR` | Fallback code of `ToolResults.errorJson` if no code provided. | `ToolResults` |
| `INVALID_SECTION` | Unknown section for `inspect_spring_context`. | `ContextSection` |
| `FILTER_TOO_LONG` | Filter > 500 characters (`inspect_spring_context`, `trace_endpoint_logs`, `inspect_threads`, `inspect_loggers`, `inspect_db_stats`). | `ContextInspectionService` / `ToolArguments` |
| `INVALID_ARGUMENT` | Argument out of bounds or invalid format (numeric bounds, tags, sort order). | `ToolArguments` / `ActuatorMetricsService` / `ThreadDumpService` / `TopQueriesService` / `DbActivityService` |
| `INVALID_URL` | Malformed HTTP(S) URL, forbidden scheme, identifiers, fragment, invalid port. | `LocalhostGuard` |
| `NON_LOCALHOST_BLOCKED` | Non-localhost HTTP/Actuator target without explicit authorization | `LocalhostGuard` |
| `INVALID_JDBC_URL` | Malformed JDBC URL, multi-hosts, invalid port. | `LocalhostGuard` |
| `UNSUPPORTED_DB` | URL JDBC other than `jdbc:postgresql:`. | `LocalhostGuard` |
| `FORBIDDEN_JDBC_PARAM` | Forbidden JDBC host/redirect parameter. | `LocalhostGuard` |
| `NON_LOCALHOST_DB_BLOCKED` | Non-localhost PostgreSQL database without explicit authorization | `LocalhostGuard` |
| `INVALID_HTTP_METHOD` | Missing or empty HTTP method. | `TargetHttpClient` |
| `METHOD_NOT_ALLOWED` | Method other than `GET`, `HEAD`, `OPTIONS`, `POST`. | `TargetHttpClient` |
| `INVALID_PATH` | Empty, absolute, `//`, backslash or control characters path. | `TargetHttpClient` |
| `INVALID_HEADERS` | Invalid `headersJson`, forbidden header or control character in a value. | `HeadersParser` |
| `TOO_MANY_HEADERS` | More than 50 headers. | `HeadersParser` |
| `BODY_NOT_ALLOWED` | Body provided outside `POST`. | `TargetHttpClient` |
| `BODY_TOO_LARGE` | Body > 64 Kio. | `TargetHttpClient` |
| `ACTUATOR_ACCESS_DENIED` | Protected Actuator (HTTP 401/403). | `ActuatorClient` |
| `ACTUATOR_ENDPOINT_NOT_FOUND` | Absent/uneexposed Actuator endpoint (HTTP 404). | `ActuatorClient` |
| `ACTUATOR_HTTP_ERROR` | Other error HTTP status. | `ActuatorClient` |
| `ACTUATOR_INVALID_RESPONSE` | Empty or invalid Actuator JSON response. | `ActuatorClient` |
| `ACTUATOR_RESPONSE_TOO_LARGE` | Actuator response > 16 Mio. | `ActuatorClient` |
| `TARGET_UNREACHABLE` | Target application unreachable (transport). | `ActuatorClient` |
| `LOGGER_NOT_FOUND` | Unknown logger or uneexposed `loggers` endpoint. | `ActuatorClient` |
| `LOGGER_LEVEL_REJECTED` | Level rejected by Actuator (HTTP 400). | `ActuatorClient` |
| `INVALID_LOGGER_NAME` | Invalid logger name. | `BurstDebugService` |
| `INVALID_LOG_LEVEL` | Level other than `DEBUG`/`TRACE`. | `BurstDebugService` |
| `LOG_FILE_NOT_CONFIGURED` | `SPRINGLENS_LOG_FILE` absent or invalid path. | `LogTailService` |
| `LOG_FILE_NOT_FOUND` | Log file does not exist. | `LogTailService` |
| `LOG_FILE_UNREADABLE` | Path not readable or not a regular file. | `LogTailService` |
| `LOG_READ_FAILED` | I/O error during reading new lines. | `LogTailService` |
| `EMPTY_SQL` | Empty SQL or no instruction. | `ReadOnlySqlValidator` |
| `SQL_TOO_LONG` | SQL > 100 000 characters. | `ReadOnlySqlValidator` |
| `ONLY_SELECT_ALLOWED` | Instruction other than `SELECT` / `WITH ... SELECT`. | `ReadOnlySqlValidator` |
| `MULTI_STATEMENT_NOT_ALLOWED` | Multiple SQL instructions. | `ReadOnlySqlValidator` |
| `FORBIDDEN_SQL_KEYWORD` | Destructive keyword, DDL, transaction or administration. | `ReadOnlySqlValidator` |
| `FORBIDDEN_LOCKING_CLAUSE` | `FOR UPDATE` / `FOR SHARE` / `FOR NO KEY UPDATE` / `FOR KEY SHARE`. | `ReadOnlySqlValidator` |
| `FORBIDDEN_SQL_FUNCTION` | Side-effect SQL function. | `ReadOnlySqlValidator` |
| `INVALID_SQL` | NUL or unbalanced parentheses. | `ReadOnlySqlValidator` |
| `DB_NOT_CONFIGURED` | `SPRINGLENS_DB_URL` empty. | `ReadOnlyJdbcExecutor` |
| `DB_UNREACHABLE` | PostgreSQL connection impossible. | `ReadOnlyJdbcExecutor` |
| `DB_ERROR` | SQL error or failed JDBC operation. | `ReadOnlyJdbcExecutor` |
| `EXPLAIN_NO_RESULT` | `EXPLAIN` with no rows. | `SqlExplainService` |
| `INVALID_EXPLAIN_OUTPUT` | Non-JSON `EXPLAIN` output or unexpected format. | `SqlExplainService` / `ExplainPlanSynthesizer` |
| `METRIC_NOT_FOUND` | Unknown metric name for `inspect_actuator_metrics`. | `ActuatorMetricsService` |
| `INVALID_LEVEL_FILTER` | Invalid log level for `trace_endpoint_logs` (`levelFilter`). | `EndpointLogTraceService` |
| `PG_STAT_STATEMENTS_UNAVAILABLE` | `pg_stat_statements` view absent or extension not loaded (`inspect_top_queries`, `diagnose_setup`). | `TopQueriesService` / `SetupDiagnosisService` |
| `MISSING_FK_INDEX` | **Warning**: FK without supporting index. | `SchemaRenderer` |

## 5. Known Limits

- **No local access control**: anyone can start the process or speak to its `stdin` and call the tools. SpringLens is
  designed for a personal development machine.
- **Shared logs**: `trace_endpoint_sql` assigns all SQL written during the call, including those from possible concurrent
  traffic. Use a quiet environment or a dedicated endpoint.
- **Heuristic masking**: keyword and pattern masking covers common cases but does not replace a review of what the
  application exposes in Actuator or its logs. Values not sensitive in the sense of keywords (business data, emails, etc.)
  are returned as-is.
- **`EXPLAIN ANALYZE` actually executes the query** (`explain_sql_query` and `suggest_indexes` with `analyze=true`)
  in a read-only rolled-back transaction: authorized functions can be costly (30 s timeout) and some non-listed `VOLATILE`
  functions may have external effects (sequences excluded, but no arbitrary extension). Use `analyze=false` by default
  in doubt and restrict PostgreSQL privileges.
- **`SPRINGLENS_ALLOW_NON_LOCALHOST=true`** voluntarily widens the network scope; other protections (masking, read-only,
  logger restoration) remain active.
- **Log windows**: reading is bounded (lines/bytes) and may miss SQL or events if the file is truncated or rotated during
  the call; the `truncated` flag and `log.linesRead` allow detecting this.
- **`inspect_db_activity` SQL**: the returned SQL text is normalized (literals replaced by `?`) but is not remasked
  afterwards, to preserve the `?` placeholders; session metadata is, however, masked.

## 6. Verify the Guardrails

Unit tests lock these rules (no external services required):

| Guard | Main Tests |
|---|---|
| Local scope | `LocalhostGuardTest`, `StartupSecurityValidatorTest`, `SpringLensPropertiesTest` |
| Masking | `SecretMaskerTest`, `ContextInspectionServiceTest`, `ActuatorClientTest`, `TargetHttpClientTest`, `ActuatorMetricsServiceTest`, `ThreadDumpServiceTest`, `EndpointLogTraceServiceTest`, `EndpointDiagnosisServiceTest`, `SetupDiagnosisServiceTest`, `TopQueriesServiceTest`, `DbStatsServiceTest`, `IndexSuggestionServiceTest`, `BurstDebugServiceTest` |
| SQL-only / JDBC | `ReadOnlySqlValidatorTest`, `ReadOnlyJdbcExecutorTest`, `SqlExplainServiceTest`, `DbSchemaServiceTest`, `DbActivityServiceTest`, `DbStatsServiceTest`, `TopQueriesServiceTest`, `IndexSuggestionServiceTest`, `SetupDiagnosisServiceTest` |
| Logger restoration | `BurstDebugServiceTest`, `ActuatorClientTest` |
| MCP exposure / errors | `McpToolsConfigTest`, `ToolResultsTest` |
| Logs / N+1 | `LogTailServiceTest`, `LogLineParserTest`, `SqlLogParserTest`, `SqlNormalizerTest`, `NPlusOneDetectorTest`, `EndpointTraceServiceTest`, `EndpointLogTraceServiceTest`, `EndpointDiagnosisServiceTest` |
| Inspection tools | `ActuatorMetricsServiceTest`, `ThreadDumpServiceTest`, `ThreadDumpAnalyzerTest`, `LoggersInspectionServiceTest`, `SetupDiagnosisServiceTest`, `DbActivityServiceTest`, `DbStatsServiceTest`, `TopQueriesServiceTest`, `IndexSuggestionServiceTest` |