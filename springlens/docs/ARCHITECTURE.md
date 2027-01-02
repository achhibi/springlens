# SpringLens Architecture

SpringLens is a standalone **STDIO** MCP server (single Java 21 process, Spring Boot 4.2.1) that observes a local
Spring Boot application and its PostgreSQL database **without ever modifying them**. This document describes its
components, flows and design decisions. Detailed tool contracts are in [`TOOLS.md`](TOOLS.md) and the security model
in [`SECURITY.md`](SECURITY.md).

## 1. Guiding Principles

| Principle | Code Implementation |
|---|---|
| **Local only** | `LocalhostGuard` validates the target URL, Actuator URL and JDBC URL at startup (`StartupSecurityValidator`) and on every call. |
| **Read-only** | `ReadOnlySqlValidator` accepts only `SELECT` / `WITH ... SELECT`; `ReadOnlyJdbcExecutor` enforces `setReadOnly(true)`, `setAutoCommit(false)` and systematic `rollback()`. The only HTTP writes are `POST /actuator/loggers/{name}`, always followed by restoration. |
| **No secret leakage** | `SecretMasker` masks sensitive keys/headers/text (`***MASKED***`) before any filtering, preview or client return. Request and response headers are never returned. |
| **`stdout` reserved for JSON-RPC** | Logback writes exclusively to `stderr` (`logback-spring.xml`), Spring banner and ANSI colors are disabled. |
| **Stable error contract** | All business errors are `SpringLensException` with codes from `ErrorCodes`, serialized by `ToolResults` as `{"error","message","hint"}`. |
| **Before any side effect** | `TargetHttpClient.prepare` validates method, path, headers, body and URL before any lock acquisition, any log snapshot or any logger level modification. When optional OAuth2 is enabled, `prepareAuthorization` completes the browser login before the lock and binds the token to the prepared request so execution never calls the token provider under the lock. |
| **Optional OAuth2** | Disabled by default. `OAuth2TokenService` performs Authorization Code + PKCE (S256) on demand, caches tokens in memory, and feeds `TargetHttpClient` (and optionally `ActuatorClient`). |

## 2. Component Overview

```mermaid
flowchart TB
    subgraph Client["MCP Client (Claude Desktop / Claude Code)"]
        CL["JSON-RPC on stdin/stdout"]
    end

    subgraph Boot["SpringLens Process (Spring Boot, web-application-type=none)"]
        MCP["Spring AI MCP Server<br/>(STDIO, sync)"]
        CFG["config/<br/>SpringLensProperties · HttpClientConfig · JsonConfig<br/>McpToolsConfig · StartupSecurityValidator"]
        TOOLS["tools/<br/>ContextTools · TraceTools · ExplainTools<br/>SchemaTools · BurstDebugTools · EndpointLogTools<br/>EndpointDiagnosisTools · ActuatorMetricsTools · ThreadsTools<br/>LoggersTools · SetupTools · DbActivityTools<br/>DbStatsTools · TopQueriesTools · IndexSuggestionTools<br/>ToolResults"]
        CTX["service/context/<br/>BeansProjector · ConditionsProjector<br/>MappingsProjector · EnvProjector · FlywayProjector"]
        SVC["service/<br/>ContextInspectionService · EndpointTraceService · EndpointLogTraceService<br/>EndpointDiagnosisService · ActuatorMetricsService · ThreadDumpService · ThreadDumpAnalyzer<br/>LoggersInspectionService · SetupDiagnosisService<br/>SqlExplainService · ExplainPlanSynthesizer · DbSchemaService · DbSchemaAnalyzer<br/>DbActivityService · DbStatsService · TopQueriesService · IndexSuggestionService"]
        SCHEMA["service/schema/<br/>SchemaSnapshotLoader · SchemaRenderer · SchemaSnapshot"]
        LOGSVC["service/<br/>LogTailService · LogLineParser · SqlLogParser · SqlNormalizer<br/>NPlusOneDetector · TraceCoordinator · LogWindowCapture · ToolArguments"]
        CLIENTS["client/<br/>ActuatorClient · TargetHttpClient<br/>HeadersParser · ResponsePreviewReader · TransportErrors"]
        OAUTH["oauth2/<br/>OAuth2TokenService · AccessTokenProvider<br/>OAuth2Support · BrowserLauncher"]
        SEC["security/<br/>LocalhostGuard · SecretMasker<br/>SqlLexer · ReadOnlySqlValidator"]
        JDBC["service/ReadOnlyJdbcExecutor"]
    end

    Target["Target Spring Boot Application<br/>Actuator + HTTP endpoints"]
    LogFile["Target Log File<br/>(SPRINGLENS_LOG_FILE)"]
    PG["Local PostgreSQL<br/>(read-only)"]

    CL <-->|"stdin / stdout"| MCP
    MCP --> TOOLS
    TOOLS --> SVC
    TOOLS -->|"errors -> JSON"| TOOLS
    SVC --> CTX
    SVC --> SCHEMA
    SVC --> LOGSVC
    SVC --> CLIENTS
    SVC --> JDBC
    CLIENTS --> SEC
    CLIENTS --> OAUTH
    OAUTH --> SEC
    OAUTH -->|"OAuth2 token request (no redirects)"| IdP["Keycloak / Authorization Server<br/>(optional, browser login)"]
    CLIENTS -->|"HTTP GET/HEAD/OPTIONS/POST"| Target
    JDBC --> SEC
    JDBC -->|"read-only JDBC"| PG
    LOGSVC -->|"incremental read"| LogFile
    SVC -->|"POST /actuator/loggers/{name}"| CLIENTS
```

Each package has a single responsibility:

- **`tools`**: thin MCP adapters. They expose the fifteen `@Tool` methods (descriptions in English read by the model),
  delegate to the business service and wrap the call in `ToolResults.run(...)`. Each `*Tools` class is a `@Component`
  collected by the `ToolCallbackProvider` bean of `McpToolsConfig`.
- **`service`**: business orchestration, no MCP transport dependency. Services return Jackson 3 `ObjectNode` or records
  and are directly instantiable in tests. Cross-cutting utilities are `ToolArguments` (bounds, filters, shared masking/truncation),
  `LogWindowCapture` (snapshot → call → settle → delta read) and `ThreadDumpAnalyzer` (lock wait cycle detection).
- **`service/context`**: Actuator section projectors, stateless, built with a `JsonMapper`.
- **`service/schema`**: PostgreSQL SQL catalogue loading (`SchemaSnapshotLoader`), immutable model (`SchemaSnapshot`), Java-based
  filtering/capping/JSON rendering (`SchemaRenderer`).
- **`client`**: controlled HTTP access. `ActuatorClient` reads Actuator endpoints and drives `/actuator/loggers/{name}`;
  `TargetHttpClient` separates validation (`prepare`) and execution (`execute`), with `HeadersParser` and
  `ResponsePreviewReader` as helpers.
- **`oauth2`**: optional Authorization Code + PKCE client (`OAuth2TokenService` implementing `AccessTokenProvider`),
  configuration validation (`OAuth2Support`), browser launcher abstraction (`BrowserLauncher` /
  `DesktopBrowserLauncher`). No token is persisted or exposed outside the HTTP clients.
- **`security`**: scope guard (`LocalhostGuard`), masking (`SecretMasker`), SQL analysis (`SqlLexer` and `ReadOnlySqlValidator`).
- **`config`**: `SPRINGLENS_*` variable-bound properties, `RestClient` without redirects, `JsonMapper`, MCP exposure,
  fail-fast startup validation (including OAuth2 endpoints/redirect URI when enabled).

## 3. Tool Call Life Cycle

```mermaid
sequenceDiagram
    participant C as Client MCP
    participant T as *Tools (@Tool)
    participant R as ToolResults
    participant S as Business Service
    participant X as Clients / JDBC / Logs

    C->>T: tools/call (JSON arguments)
    T->>R: run(jsonMapper, tool name, supplier)
    R->>S: business call
    S->>X: validations then operations
    alt Success
        X-->>S: data
        S-->>R: ObjectNode / record
        R-->>C: compact JSON
    else SpringLensException
        S-->>R: code + message + hint
        R-->>C: {"error":"CODE","message":"...","hint":"..."}
    else Unexpected Exception
        R->>R: log.error on stderr
        R-->>C: {"error":"INTERNAL_ERROR","message":"...generic..."}
    end
```

`ToolResults` is the sole error-to-JSON conversion point. It never exposes stack traces or internal details.

## 4. Fifteen Tools Flow

### 4.1 `inspect_spring_context` — Actuator projection

`ContextInspectionService`:

1. converts `section` to `ContextSection` (`BEANS`, `CONDITIONS`, `MAPPINGS`, `ENV`, `FLYWAY`) — `INVALID_SECTION` if unknown;
2. normalizes the filter (`trim`, empty → `null`, > 500 chars → `FILTER_TOO_LONG`);
3. reads `GET /actuator/<id>` via `ActuatorClient`;
4. applies `SecretMasker.maskNode` **before** any projection or filtering;
5. delegates to a dedicated projector.

| Section | Projector | Endpoint | Limit | Output |
|---|---|---|---|---|
| `beans` | `BeansProjector` | `/actuator/beans` | 300 | `count`, `totalCount`, `matchedCount`, `truncated`, `beans[]` |
| `conditions` | `ConditionsProjector` | `/actuator/conditions` | 100 per side | `counts`, `returned`, `truncated`, `positiveMatches[]`, `negativeMatches[]` |
| `mappings` | `MappingsProjector` | `/actuator/mappings` | 200 | `count`, `totalCount`, `matchedCount`, `truncated`, `mappings[]` |
| `env` | `EnvProjector` | `/actuator/env` | 300 | `activeProfiles`, `defaultProfiles`, `count`, `totalCount`, `matchedCount`, `truncated`, `properties[]` |
| `flyway` | `FlywayProjector` | `/actuator/flyway` | 200 | `counts.migrations`, `counts.failed`, `matchedCount`, `count`, `truncated`, `migrations[]` |

`ActuatorPayload` centralizes defensive JSON node reading (absent fields, nulls, objects or arrays depending on the Spring Boot version)
and case-insensitive filter test. Payloads are never modified in place.

### 4.2 `trace_endpoint_sql` — HTTP call and log delta

```mermaid
sequenceDiagram
    participant C as Client MCP
    participant E as EndpointTraceService
    participant K as TraceCoordinator
    participant L as LogTailService
    participant H as TargetHttpClient
    participant T as Target Application

    C->>E: trace(method, path, headersJson, body)
    E->>H: prepare(...) — complete validation, no network
    E->>H: prepareAuthorization(request) — optional OAuth2 login, before lock
    E->>K: runExclusive(...)
    K->>L: snapshot() — end-of-file position BEFORE call
    K->>H: execute(request)
    H->>T: HTTP request (never followed)
    T-->>H: status + body
    H-->>K: HttpCallResult (status, duration, masked preview)
    K->>L: settle() then readNew(snapshot, 5 000 lines, 4 Mio)
    L-->>K: new lines + truncated
    K->>K: SqlLogParser -> SqlNormalizer -> NPlusOneDetector
    K-->>E: trace ObjectNode
    E-->>C: compact JSON
    K->>K: finally: unlock
```

Key points:

- Validation (`prepare`) occurs **before** lock acquisition and before any snapshot. When OAuth2 is enabled,
  `prepareAuthorization` may open the browser login, still before acquiring the lock or snapshotting the log, and
  stores the resulting bearer token on the prepared request for `execute` to reuse without any provider call inside
  the lock.
- HTTP 4xx/5xx status is a normal result; only a transport error feeds `httpError`.
- A snapshot or log file configuration error fails before the target call. A read error after the call is logged as `WARN`
  and exposed in `log.error` without masking the HTTP result.
- `SqlLogParser` recognizes Hibernate (`org.hibernate.SQL` multi-line, `Hibernate:`), `org.hibernate.SQL_SLOW`,
  datasource-proxy (`Query:[...]`), `JdbcTemplate` (`Executing [prepared] SQL statement [...]`) and Spring Boot log formats;
  it ignores parameter binding lines.
- `SqlNormalizer` relies on `SqlLexer`: comments removed, literals replaced by `?`, keywords lowercase, compacted spaces —
  no raw value emerges.
- `NPlusOneDetector` aggregates and sorts by descending count then ascending SQL; an alert is emitted for `count > 3`.

### 4.3 `debug_burst` — temporary logger level and guaranteed restoration

```mermaid
sequenceDiagram
    participant B as BurstDebugService
    participant K as TraceCoordinator
    participant A as ActuatorClient
    participant L as LogTailService
    participant H as TargetHttpClient

    B->>B: validate loggerName, level (DEBUG/TRACE), prepare(request)
    B->>B: prepareAuthorization(request) + actuatorClient.prepareAuthorization() (optional OAuth2)
    B->>K: runExclusive(...)
    K->>A: GET /actuator/loggers/{name}
    A-->>K: originalConfiguredLevel, originalEffectiveLevel
    K->>K: restoreArmed = true
    K->>A: POST /actuator/loggers/{name} {configuredLevel: requested}
    K->>L: snapshot()
    K->>H: execute(request)
    K->>L: settle() then readNew(snapshot, 200 lines, 2 Mio)
    K->>A: finally: exact configuredLevel restoration + GET verification
    A-->>K: read level (retry max 2 if mismatch/error)
    K-->>B: lines, levelRestored, restoreAttempts, optional restoreError
```

The safety invariant is: `restoreArmed` is set **before** the modification `POST` and the restoration runs in the `finally`,
even if the `POST`, snapshot, HTTP call or log reading fails. A definitive failure is logged as `ERROR` on `stderr` and
signalled in the response (`levelRestored=false`, `restoreError`).

### 4.4 `explain_sql_query` — PostgreSQL EXPLAIN

`SqlExplainService`:

1. validates and cleans the SQL via `ReadOnlySqlValidator.validateAndClean` (`SqlLexer` ignores comments, strings,
   quoted identifiers): a single `SELECT` or `WITH ... SELECT`, no destructive keyword, lock or dangerous function;
2. executes `EXPLAIN (FORMAT JSON) <sql>` or `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) <sql>` in
   `ReadOnlyJdbcExecutor` with a 30 s statement timeout;
3. synthesizes the JSON output with `ExplainPlanSynthesizer` (cost, time, `rowsScanned`, buffers, `seqScans`,
   `warnings`, flattened `nodes` pre-order capped at 100);
4. adds the normalized SQL in the `sql` field.

`SqlExplainService.explain` is also called by `IndexSuggestionService` for `suggest_indexes` (§4.6).

### 4.5 `inspect_db_schema` — Schema loading and rendering

`DbSchemaService` orchestrates two collaborators:

- **`SchemaSnapshotLoader`** executes five read-only catalogue queries (`information_schema.columns` for columns,
  `table_constraints`/`key_column_usage` for primary keys, `pg_constraint`/`pg_attribute` for foreign keys,
  `pg_indexes` for definitions, then `pg_index` for `indisunique`/`indisvalid`/predicate and `INCLUDE` columns).
  System schemas are excluded. The "index supports FK" status is calculated for **all** tables via
  `DbSchemaAnalyzer.supportsForeignKey`. The same loader is reused by `suggest_indexes`.
- **`SchemaRenderer`** sorts tables, applies Java filtering (never in SQL), caps 100 tables and calculates
  `MISSING_FK_INDEX` warnings on **all** tables before filtering/capping, so a filter never hides a global issue.

An index supports a foreign key if it is valid, non-partial, and its N leading key columns exactly match the N FK columns
(order irrelevant). `INCLUDE` columns, expressions and `WHERE` predicates do not count as key columns.

### 4.6 Supplementary Inspection and Diagnostic Tools

The ten additional tools introduce no write to base, no listen port and no durable configuration change; their detailed
contracts are in [`TOOLS.md`](TOOLS.md).

- **`trace_endpoint_logs`** (`EndpointLogTraceService`): validates `TargetHttpClient.prepare`, `levelFilter`
  (`INVALID_LEVEL_FILTER`) and `loggerFilter` (`FILTER_TOO_LONG`) **before** acquiring the lock and reading the log;
  under `TraceCoordinator`, `LogWindowCapture` does snapshot → call → `settle` → delta read
  (`LOG_TRACE_MAX_LINES`/`LOG_TRACE_MAX_BYTES`), then `LogLineParser` analyses lines (levels, stacks, root cause),
  `EndpointLogTraceService` filters by minimum level and logger, masks/truncates and caps at 200 entries.
- **`diagnose_endpoint`** (`EndpointDiagnosisService`): opens the log file only if `includeSql` or `includeLogs` is true;
  otherwise `log` is absent and `SPRINGLENS_LOG_FILE` is not required. Under `TraceCoordinator`, `LogWindowCapture`
  captures the delta (`DIAGNOSE_MAX_LINES`/`DIAGNOSE_MAX_BYTES`); SQL is aggregated by `SqlLogParser` → `SqlNormalizer`
  → `NPlusOneDetector`, WARN/ERROR/FATAL events (50 max) and distinct root causes (20 max) are derived via `LogLineParser`.
- **`inspect_actuator_metrics`** (`ActuatorMetricsService`): validates `metric` and `tagsJson` before any call
  (`INVALID_ARGUMENT`), calls `GET /metrics` or `GET /metrics/{metric}?tag=…..value`, translates 404 to
  `METRIC_NOT_FOUND`, masks via `SecretMasker.maskNode` and applies limits (300 names, 50 measurements, 100 available
  tags, 200 values per tag).
- **`inspect_threads`** (`ThreadDumpService`): `GET /threaddump`, `maskNode`, then `ThreadDumpAnalyzer` detects cycles
  `threadId → lockOwnerId` (20 max); state counters and total are calculated on **all** threads before filtering; 200
  returned threads, frames capped at `maxStackFrames`, text masked/truncated to 300 characters.
- **`inspect_loggers`** (`LoggersInspectionService`): `GET /loggers`, sorted by name, max 300 loggers, names masked
  and truncated individually (no global `maskNode`), levels normalized to uppercase.
- **`diagnose_setup`** (`SetupDiagnosisService`): validates URLs and host policy (`LocalhostGuard`), reports the
  OAuth2 enabled/disabled state (never the client secret), probes `/health` then `beans`, `conditions`, `mappings`,
  `env`, `flyway`, `loggers`, `metrics` and `threaddump` via `ActuatorClient`,
  controls log file metadata (`LogTailService`: absent, empty, unreadable, not modified > 15 minutes) and executes
  via `ReadOnlyJdbcExecutor` `SELECT 1` then `SELECT to_regclass('pg_stat_statements') IS NOT NULL`. Failures are
  reported in `checks[]` (global status `OK`/`WARN`/`FAIL`), never raised as business errors.
- **`inspect_db_activity`** (`DbActivityService`): two fixed queries (`pg_stat_activity`, then `pg_locks` for
  blocking chains), Java-based filtering/sorting (`durationMs` descending then PID), SQL normalized by `SqlNormalizer`
  and truncated to 2 000 characters **without remasking** (the `?` placeholders would be destroyed), masked metadata,
  100 blocking edges and max 200 sessions (`maxRows` default 50).
- **`inspect_db_stats`** (`DbStatsService`): two fixed queries (`pg_stat_user_tables`, `pg_stat_user_indexes` joined
  to `pg_index`), Java filter, max 200 tables, unused indexes (`idx_scan = 0` non-null) uncapped, `deadTupleRatio`
  rounded, `constraintBacked`/`droppable`, masked/truncated names to 200 characters.
- **`inspect_top_queries`** (`TopQueriesService`): a fixed query on `pg_stat_statements` (`query IS NOT NULL`), Java
  aggregation by normalised then masked/truncated query, sorted `totalTime`/`meanTime`, `limit` 1–100; a `DB_ERROR`
  containing `SQLState 42P01` or `55000` is translated to `PG_STAT_STATEMENTS_UNAVAILABLE`.
- **`suggest_indexes`** (`IndexSuggestionService`): calls `SqlExplainService.explain(sql, analyze)` then loads the
  schema via `ReadOnlyJdbcExecutor.execute(schemaSnapshotLoader::load)`. For each `Seq Scan` with `relation` and
  `filter`, it resolves the table (case-insensitive, `public` preferred on tie), extracts up to 4 filter columns
  (whole word, appearance order), ignores suggestions already covered by a valid non-partial index
  (`DbSchemaAnalyzer.parseIndexDefinition`), deduplicates and caps at 20 suggestions. No DDL generated or executed
  (`ddlExecuted=false`).

## 5. Network and JDBC Access

### 5.1 `TargetHttpClient`

- `prepare(...)` validates the method (`GET`, `HEAD`, `OPTIONS`, `POST`), analyses `headersJson` with `HeadersParser`
  (max 50 headers, value 8 Kio, JSON 32 Kio, valid HTTP header names, case-insensitive duplicates forbidden,
  client-prohibited headers), validates the path (relative, single `/`, no control characters or backslashes),
  the body (`POST` only, max 64 Kio) and the final URL via `LocalhostGuard` (simple concatenation, never `URI.resolve`);
- `prepareAuthorization(request)` is a no-op when OAuth2 is disabled or when `headersJson` already contains an
  `Authorization` header (case-insensitive); otherwise it acquires or refreshes the bearer token before any lock,
  log snapshot or logger change and stores it on the prepared request;
- `execute(...)` uses the shared `RestClient` (JDK `HttpClient` HTTP/1.1, `Redirect.NEVER`, 3 s / 30 s timeouts),
  reuses the token acquired by `prepareAuthorization` (so a refresh threshold crossing during the operation cannot
  trigger a provider call under the lock; a direct `execute`/`call` without preflight resolves it at execution time),
  attaches `Authorization: Bearer <token>` when OAuth2 is enabled and no explicit `Authorization` header is present,
  reads the preview via `ResponsePreviewReader` (4 Kio read, masking **before** truncation to 1 024 characters,
  binary omitted) and converts transport errors into `HttpCallResult` (`statusCode == null`, `transportError`).

### 5.2 `ActuatorClient`

Reads Actuator endpoints in JSON via `getJson(path)` (`/beans`, `/conditions`, `/mappings`, `/env`, `/flyway`,
`/health`, `/loggers`, `/metrics`, `/metrics/{metric}?tag=…`, `/threaddump`) — response capped at 16 Mio, masked
error extracts and truncated to 300 characters — and exposes `getLoggerLevels` / `setLoggerLevel` for
`/loggers/{name}`. Statuses 401/403 become `ACTUATOR_ACCESS_DENIED`, 404 `ACTUATOR_ENDPOINT_NOT_FOUND` or
`LOGGER_NOT_FOUND`, 400 on logger level `LOGGER_LEVEL_REJECTED`; `ActuatorMetricsService` translates 404 to
`METRIC_NOT_FOUND`. Every URL is re-validated by `LocalhostGuard`. When both `springlens.oauth2.enabled` and
`springlens.oauth2.apply-to-actuator` are true, the same bearer token is attached; `prepareAuthorization()` lets callers
complete a login before taking a lock or performing a side effect and caches the token for the current thread until
`clearPreparedAuthorization()` is called (done in a `finally` by `BurstDebugService`). Open Actuator endpoints are
unaffected by default.

### 5.3 `ReadOnlyJdbcExecutor`

For each operation:

```
open connection (DriverManager, no pool)
  -> guard.validateJdbcUrl(url)
  -> connection.setReadOnly(true)
  -> connection.setAutoCommit(false)
  -> work.apply(connection)        // statements with 30 s timeout
  -> finally: connection.rollback()
  -> finally: connection.close()
```

`SQLException` messages are masked and truncated to 500 characters before being returned.

### 5.4 Optional OAuth2 Authorization Code + PKCE

`OAuth2TokenService` is the only token holder. It is used lazily, on the first target call (or Actuator call when
`apply-to-actuator=true`) that lacks an explicit `Authorization` header:

1. use the cached access token while it is valid (expiry is `expires_in` minus a bounded skew);
2. if a refresh token is available, try `grant_type=refresh_token`; a failure discards the cache and falls through;
3. otherwise validate the authorization/token endpoints with `LocalhostGuard` and require HTTPS for remote endpoints
   (plaintext HTTP is accepted only for `localhost`/`127.0.0.1`), generate a random PKCE `code_verifier`
   and `state`, start the loopback `HttpServer` callback on `127.0.0.1:<port>`, open the system browser on the
   authorization URL (`response_type=code`, `redirect_uri`, `scope`, `state`, `code_challenge` with `S256`),
   wait up to `authorization-timeout`;
4. on callback, verify the method, path, single-use flag, `state` (constant time), absence of `error`, and the code;
   stop the listener in a `finally`;
5. exchange the code with `grant_type=authorization_code`, `code_verifier` and optional `client_secret` using the
   shared no-redirect `RestClient`; parse only the expected JSON fields and sanitize token-endpoint errors;
6. return the access token to the client, never to a tool response or log.

Ordering guarantee: `BurstDebugService` calls both `TargetHttpClient.prepareAuthorization` and
`ActuatorClient.prepareAuthorization` before the exclusive lock, so a pending login never holds `TraceCoordinator` or
leaves a logger modified. The prepared tokens are then reused inside the lock (and cleared in a `finally`), so a token
refresh threshold crossed between preflight and execution cannot trigger a refresh or browser flow under the lock.

### 5.5 Incremental Log Reading

`LogTailService` captures the file size and file key (`BasicFileAttributes.fileKey`) before the call, then reads only
the added bytes within a bounded window (lines and bytes). On rotation (key changed) or truncation
(`copytruncate`, size smaller than offset), reading resumes at the beginning of the file. The stream is read via
`FileChannel` in UTF-8; lines are split on `\n` with optional `\r` removal.

## 6. Concurrency

`TraceCoordinator` serializes end-to-end `trace_endpoint_sql`, `debug_burst`, `trace_endpoint_logs` and
`diagnose_endpoint` with a fair `ReentrantLock` and release in a `finally`. Without this, two operations could read
the same log delta or interfere with each other (notably a temporary logger level). The other tools
(`inspect_spring_context`, `explain_sql_query`, `inspect_db_schema`, `inspect_actuator_metrics`,
`inspect_threads`, `inspect_loggers`, `diagnose_setup`, `inspect_db_activity`, `inspect_db_stats`,
`inspect_top_queries`, `suggest_indexes`) do not take this lock. SpringLens does not control parallel traffic from
other clients on the target application: documentation recommends tracing without concurrent traffic.

## 7. Error Management

- `ErrorCodes` centralizes all stable codes (`INVALID_SECTION`, `NON_LOCALHOST_BLOCKED`, `FORBIDDEN_SQL_KEYWORD`,
  `MISSING_FK_INDEX`…). Business classes must never use literals.
- `SpringLensException` carries `code`, `message` (English, factual) and optional `hint`.
- `ToolResults` converts `SpringLensException` to `{"error":"CODE","message":"...","hint":"..."}` and any other
  exception to generic `INTERNAL_ERROR` after `stderr` logging.
- The full catalogue and per-tool errors are documented in [`TOOLS.md`](TOOLS.md) and [`SECURITY.md`](SECURITY.md).

## 8. Startup and Configuration

1. Spring Boot starts without web server (`spring.main.web-application-type=none`) and without banner.
2. `SpringLensProperties` binds `springlens.*` from `SPRINGLENS_*` variables; `allowNonLocalhost` is stored as `String`
   to accept only the literal `true` (case-insensitive, tolerating spaces around it).
3. `StartupSecurityValidator.afterPropertiesSet` validates the target URL, the Actuator URL and, if specified,
   the JDBC URL: a non-localhost host blocks startup except explicit authorization. When OAuth2 is enabled, it also
   validates the authorization/token endpoints (local-scope guard plus HTTPS required for remote endpoints) and the
   loopback redirect URI.
4. `McpToolsConfig` exposes the fifteen tools as `ToolCallbackProvider`; Spring AI publishes them on STDIO (historical
   `initialize` handshake by default, `SPRING_AI_MCP_SERVER_PROTOCOL=MODERN` as option).

## 9. Architecture Decisions

| Decision | Reason |
|---|---|
| STDIO without web server | Launched by Claude Desktop / Claude Code, no port to open, minimal network surface. |
| No JDBC pool or Spring `DataSource` | Guarantees a fresh connection per operation, systematic `rollback()` and `close()`, no residual connections. |
| SQL validation by PostgreSQL lexer | Avoids a hidden keyword in a comment or string being misinterpreted, while staying SQL-light. |
| `prepare`/`execute` separated | Allows failing before lock, snapshot or logger level modification. |
| Section projectors | Reduces `ContextInspectionService` to a readable facade and isolates each Actuator payload form. |
| `schema` split (snapshot / loader / renderer) | Separates SQL catalogue access, immutable model and JSON presentation. |
| Masking before filtering | Prevents a filter from revealing the presence or value of a secret. |
| Single `ToolResults` exit point | Homogeneous JSON contract and errors for the fifteen tools. |
| OAuth2 optional and lazy | Keeps open Actuator/local targets zero-config, never blocks startup on an IdP, never holds the trace lock during a browser login, and keeps tokens out of model-visible data. |
| English Javadoc/comments/docs and tool descriptions | The client model expects English tool descriptions and documentation stays consistent across the project. |

## 10. Quality and Extension

- **Javadoc**: `mvn javadoc:javadoc` generates public Javadoc with `doclint=all` without warnings.
- **Tests**: 450 unit tests JUnit Jupiter / AssertJ / Mockito, no external services.
- **Add a tool**: create a service in `service/`, a `@Tool` adapter in `tools/` using `ToolResults.run`, add it to
  `McpToolsConfig`, `McpToolsConfigTest`, then document the contract in `docs/TOOLS.md` and `README.md`.
- **Add a context section**: add a constant to `ContextSection`, a projector in `service/context/` and the wiring in
  `ContextInspectionService`.