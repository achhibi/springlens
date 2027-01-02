# CLAUDE.md — Guide for Agents Working on SpringLens

This file describes the repository's operation, useful commands, architecture, and **security invariants that must never be broken**. User documentation is in [`README.md`](README.md).

## In a Nutshell

- **SpringLens** is a **STDIO** MCP server (Java 21, Maven) that inspects a local Spring Boot application via Actuator, traces SQL and logs from an HTTP call, explains read-only PostgreSQL queries, inspects the schema, activity and PostgreSQL statistics, suggests indexes, inspects metrics/threads/loggers and captures a "burst" of logs after temporarily raising a logger's level. It can optionally act as an OAuth2 Authorization Code + PKCE client (browser login against Keycloak) for protected target endpoints; disabled by default.
- Maven coordinates: `dev.springlens:springlens:0.1.0-SNAPSHOT`, package `dev.springlens`, final JAR `target/springlens.jar` (`finalName` = `springlens`).
- Stack: Spring Boot 4.2.1, Spring AI MCP Server 2.1.1 (BOM), Spring Framework 7 (`RestClient`), Jackson 3 (`tools.jackson.databind.*`), JDK `java.net.http.HttpClient`, PostgreSQL JDBC, Logback, JUnit Jupiter 6 / AssertJ / Mockito for tests.
- **Languages**: identifiers, `@Tool`/`@ToolParam` tool descriptions, error messages and `hint` are in **English**; Javadoc, comments, `README.md`, `CLAUDE.md`, `docs/*.md`, `examples/prompts.md` and user responses are in **English**.

## Commands

```bash
mvn -q -DskipTests compile        # quick compilation
mvn test                          # 450 unit tests (no external services required)
mvn -q -Dtest=LocalhostGuardTest test
mvn -q -Dtest=TargetHttpClientTest#neverFollowsRedirects test
mvn package                       # tests + target/springlens.jar
mvn -q -DskipTests package        # JAR without tests
mvn javadoc:javadoc               # public Javadoc, doclint=all, must pass without warnings
mvn verify                        # + JaCoCo report, Checkstyle (fails only on System.out/err/printStackTrace), SpotBugs (report only)
mvn -Pit verify                   # + Failsafe *IT classes with Testcontainers (PostgreSQL, MySQL, MariaDB, Oracle Free; Docker required)
```

Smoke-test STDIO (stdout must be pure JSON-RPC; stderr contains logs):

```bash
{
  printf '%s\n' '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"smoke","version":"0"}}}'
  printf '%s\n' '{"jsonrpc":"2.0","method":"notifications/initialized"}'
  printf '%s\n' '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
  sleep 10   # Spring Boot startup takes about 7 s; stdin must remain open
} | java -jar target/springlens.jar 2>/tmp/springlens-stderr.log
```

## Architecture

```text
src/main/java/dev/springlens/
├── SpringLensApplication.java      # @SpringBootApplication + @ConfigurationPropertiesScan
├── SpringLensException.java        # RuntimeException with stable code + message + optional hint
├── ErrorCodes.java                 # central catalog of stable error/warning codes (MISSING_FK_INDEX included)
├── config/
│   ├── SpringLensProperties.java   # binding springlens.* (SPRINGLENS_*), allowNonLocalhost as String
│   ├── StartupSecurityValidator.java # @Bean DatabaseDialectResolver/DatabaseDialect/LocalhostGuard + fail-fast URL validation (InitializingBean)
│   ├── HttpClientConfig.java       # RestClient + JdkClientHttpRequestFactory (NEVER redirects, 3s/30s timeouts)
│   ├── JsonConfig.java             # JsonMapper (Jackson 3)
│   └── McpToolsConfig.java         # MethodToolCallbackProvider.builder().toolObjects(...)
├── security/
│   ├── LocalhostGuard.java         # only local HTTP(S) and JDBC URLs (syntax parsed by the URL's dialect, host decision here)
│   ├── SecretMasker.java           # ***MASKED*** masking of keys/values/text/headers
│   ├── SqlLexer.java               # SQL tokenization (comments, literals, quoted identifiers)
│   └── ReadOnlySqlValidator.java   # SELECT / WITH ... SELECT only, no writes or locks
├── oauth2/
│   ├── AccessTokenProvider.java    # supplies bearer token to HTTP clients (never logged/returned)
│   ├── OAuth2TokenService.java     # lazy Authorization Code + PKCE (S256), loopback callback, in-memory cache/refresh
│   ├── OAuth2Support.java          # startup/runtime config + redirect URI validation
│   └── BrowserLauncher.java, DesktopBrowserLauncher.java # browser abstraction, stdout/stderr discarded
├── client/
│   ├── TargetHttpClient.java       # prepare/execute/call/prepareAuthorization; optional bearer injection
│   ├── HeadersParser.java          # parsing/validation of headersJson (limits, duplicate, forbidden headers)
│   ├── ResponsePreviewReader.java  # truncated preview before truncation, binaries omitted
│   ├── ActuatorClient.java         # GET JSON Actuator + GET/POST /loggers/{name}; optional bearer if configured
│   └── HttpCallResult.java, LoggerLevels.java, TransportErrors.java
├── service/
│   ├── dialect/
│   │   ├── DatabaseDialect.java        # SPI: URL parsing, forbidden params, timeouts, catalog/stats/activity/blocking/top SQL,
│   │   │                               #      isObjectUnavailable, explainCommand, lexerRules, isDangerousFunction, FK support
│   │   ├── DatabaseDialectResolver.java # springlens.database (auto|postgresql|mysql|mariadb|oracle) + URL scheme, PostgreSQL default
│   │   ├── PostgresDialect.java, MySqlDialect.java, MariaDbDialect.java (extends MySql), OracleDialect.java
│   │   ├── JdbcUrlInfo.java, ExplainCommand.java, ExplainFormat.java, LexerRules.java
│   │   └── DialectSupport.java         # package-private shared URL/name/index parsing
│   ├── ContextInspectionService.java  # facade: validation, GET Actuator, masking, section dispatch
│   ├── context/
│   │   ├── ActuatorPayload.java       # defensive JSON reading (objects/arrays/scalars) + filter
│   │   ├── ContextSection.java        # enum BEANS/CONDITIONS/MAPPINGS/ENV/FLYWAY + parsing
│   │   ├── BeansProjector.java, ConditionsProjector.java, MappingsProjector.java,
│   │   │   EnvProjector.java, FlywayProjector.java  # projection, sorting, section limits
│   ├── schema/
│   │   ├── SchemaSnapshot.java        # immutable model (tables, columns, indexes, FK)
│   │   ├── SchemaSnapshotLoader.java  # 5 read-only catalogue queries
│   │   └── SchemaRenderer.java        # Java filtering, limits, MISSING_FK_INDEX warnings
│   ├── EndpointTraceService.java      # snapshot log -> HTTP call -> delta read -> N+1
│   ├── EndpointLogTraceService.java  # trace_endpoint_logs: snapshot -> call -> delta read
│   ├── EndpointDiagnosisService.java # diagnose_endpoint: SQL from logs + WARN/ERROR + root cause
│   ├── ActuatorMetricsService.java   # inspect_actuator_metrics: metric lists/details
│   ├── ThreadDumpService.java        # inspect_threads: counters, cycles, capped stacks
│   ├── ThreadDumpAnalyzer.java       # pure lock wait cycle detection (threadId -> lockOwnerId)
│   ├── LoggersInspectionService.java# inspect_loggers: configured/effective levels
│   ├── SetupDiagnosisService.java    # diagnose_setup: configuration and availability checks
│   ├── DbActivityService.java        # inspect_db_activity: pg_stat_activity + pg_locks sessions
│   ├── DbStatsService.java           # inspect_db_stats: pg_stat_user_tables/indexes
│   ├── TopQueriesService.java        # inspect_top_queries: pg_stat_statements aggregation
│   ├── IndexSuggestionService.java   # suggest_indexes: EXPLAIN + snapshot, no DDL
│   ├── ToolArguments.java            # shared bounds, filters and masking/truncation
│   ├── LogLineParser.java           # structured log parsing, stacks, root cause
│   ├── TraceCoordinator.java          # exclusive lock shared by the 4 log window tools
│   ├── BurstDebugService.java         # temporary log level + guaranteed restoration
│   ├── LogTailService.java            # snapshot/readNew/settle; line and byte caps
│   ├── SqlLogParser.java              # multi-format SQL extraction from log lines
│   ├── SqlNormalizer.java             # literals -> ?, lowercase, normalized spaces
│   ├── NPlusOneDetector.java          # aggregation, count desc then sql asc, alert if count > 3
│   ├── ReadOnlyJdbcExecutor.java      # setReadOnly(true), setAutoCommit(false), guaranteed rollback/close
│   ├── SqlExplainService.java         # EXPLAIN (ANALYZE, BUFFERS) FORMAT JSON
│   ├── ExplainPlanSynthesizer.java    # plan synthesis (cost, time, rowsScanned, seqScans, buffers)
│   ├── DbSchemaService.java           # facade: ReadOnlyJdbcExecutor + SchemaSnapshotLoader + SchemaRenderer
│   ├── DbSchemaAnalyzer.java          # parseIndexDefinition, supportsForeignKey
│   └── LogWindowCapture.java        # snapshot -> call -> settle -> delta read
└── tools/
    ├── ToolResults.java            # runs a tool call, serializes to compact JSON, maps errors
    ├── ContextTools.java, TraceTools.java, ExplainTools.java, SchemaTools.java, BurstDebugTools.java
    ├── EndpointLogTools.java, EndpointDiagnosisTools.java, ActuatorMetricsTools.java, ThreadsTools.java
    ├── LoggersTools.java, SetupTools.java, DbActivityTools.java, DbStatsTools.java, TopQueriesTools.java
    └── IndexSuggestionTools.java
```

Resources: `application.yml` (STDIO, `springlens.*`, no `protocol` property → historical STDIO handshake) and
`logback-spring.xml` (single `STDERR` appender, `NopStatusListener`, no stdout output).

Repository documentation: `README.md` (user), `docs/ARCHITECTURE.md` (components and flows), `docs/TOOLS.md`
(contract of the 15 tools), `docs/SECURITY.md` (threats, safeguards, code catalogue).

## Non-negotiable Invariants

Any modification must preserve these rules; existing tests enforce them, add more if you introduce new ones.

1. **`stdout` = JSON-RPC only.** No `System.out`, never a Logback stdout appender, never `printStackTrace()` (use SLF4J). Spring banner and ANSI colors are disabled in `application.yml`.
2. **Local scope.** `LocalhostGuard` only allows `localhost` and `127.0.0.1` (a single host), in HTTP(S) and JDBC PostgreSQL. Only `SPRINGLENS_ALLOW_NON_LOCALHOST` literally set to `true` (case-insensitive) lifts the restriction. URLs with identifiers, fragments, multi-hosts, or `host`/`pghost`/`hosts`/`multihost`/`loadbalancehosts`/`targetservertype` parameters are always refused. Validation occurs at startup (`StartupSecurityValidator`) **and** on every call (`TargetHttpClient.prepare`, `ActuatorClient`, `ReadOnlyJdbcExecutor`).
3. **Secret masking with `***MASKED***`.** Any key/header containing `password`, `secret`, `token`, `key`, `credential`, `auth`, `jwt` or `cookie` (case-insensitive substring) has its entire value masked, including objects (`{value, origin}`), before any filtering or preview. `SecretMasker` never mutates its inputs. Request/response headers are never returned or logged.
4. **100% read-only SQL.** `ReadOnlySqlValidator` accepts only a `SELECT` instruction or `WITH ... SELECT` (comments and literals ignored); refuses multi-instruction, write/DDL, `SELECT INTO`, locks (`FOR UPDATE/SHARE/NO KEY UPDATE/KEY SHARE`) and dangerous functions (`nextval`, `setval`, `pg_terminate_backend`, `dblink`, etc.). `ReadOnlyJdbcExecutor` performs `setReadOnly(true)` → `setAutoCommit(false)` → query (30 s timeout) → `rollback()` → `close()` in a `finally`, even on failure. Table filters and names are never concatenated in the SQL.
5. **Guaranteed log level restoration.** In `BurstDebugService`, the order is: validation → lock → `getLoggerLevels` → `restoreArmed = true` → `setLoggerLevel` → snapshot → call → collection → `finally` exact restoration of the `configuredLevel` (including `null`) + `GET` verification + 1 new attempt (2 max total). Never move `restoreArmed = true` or the restoration outside the `finally`. A definitive failure is logged as `ERROR` and returned via `levelRestored=false` + `restoreError`.
6. **Before any side effect.** `TargetHttpClient.prepare` validates method, path, headers and body before any network call; `EndpointTraceService.trace` calls `prepare` before acquiring the lock; when OAuth2 is enabled, `prepareAuthorization` completes the browser login **before** the lock/log snapshot/logger change (see `BurstDebugService` also calling `ActuatorClient.prepareAuthorization`); log window tools (`trace_endpoint_sql`, `debug_burst`, `trace_endpoint_logs`, `diagnose_endpoint`) validate all their arguments before any log file reading, and the log snapshot is taken before the target call. A business `SpringLensException` is returned by `ToolResults` in the form `{"error":"CODE","message":"…","hint":"…"}`; any other exception is logged on stderr and converted to generic `INTERNAL_ERROR` (no internal details in the HTTP response).
7. **No implicit authentication or writing.** SpringLens does not bypass Spring Security (403 → `ACTUATOR_ACCESS_DENIED`), never follows redirects, accepts only `GET`, `HEAD`, `OPTIONS` and `POST`, and never returns response headers. Optional OAuth2 is disabled by default; when enabled it adds a bearer token only to target calls (Actuator only if `SPRINGLENS_OAUTH2_APPLY_TO_ACTUATOR=true`) and never retries a request after 401. Explicit `Authorization` in `headersJson` always wins. Tokens/client secrets must never appear in tool args, outputs, logs, errors, previews or stdout; token-endpoint errors expose only HTTP status and a sanitized OAuth2 `error` code.

## Conventions

- **Errors**: always `new SpringLensException(ErrorCodes.X, message, hint)` with an `ErrorCodes` constant (never a code literal in business code), a stable `SCREAMING_SNAKE_CASE` code and tested. Factual messages and `hint` are in English. Add a code in `ErrorCodes`, `docs/TOOLS.md`/`docs/SECURITY.md` and the relevant tests.
- **Javadoc / comments**: in **English**, with `@param`, `@return` and `@throws` on public types and methods; `mvn javadoc:javadoc` (`doclint=all`) must remain without warnings. Comments explain the "why" (security invariants, operation order), not code lines.
- **JSON**: Jackson 3 (`tools.jackson.databind.JsonNode`, `ObjectNode`, `ArrayNode`, `JsonMapper`). Note: `JsonNode` has no `put*` methods; cast to `ObjectNode` (e.g. `root.putObject("contexts").putObject(...)` returns `ObjectNode`). Tool outputs are serialized to compact JSON by `ToolResults`.
- **Services**: return `ObjectNode` or records, do not depend on Spring context (instanciable at main in tests). Clients (`TargetHttpClient`, `ActuatorClient`) keep a 4-arg constructor (no OAuth2) used by tests and a Spring `@Autowired` 5-arg constructor taking `AccessTokenProvider`. `ContextInspectionService` and `DbSchemaService` are thin facades that delegate to `service/context/*` and `service/schema/*`.
- **MCP Tools**: `@Tool(name = ..., description = ...)` and `@ToolParam(required = ..., description = ...)` in English; each `*Tools` class is a `@Component` that delegates to a service via `ToolResults.run(jsonMapper, "tool name", ...)`. `McpToolsConfig` exposes the fifteen `@Component` via the `ToolCallbackProvider` bean (`MethodToolCallbackProvider.builder().toolObjects(...)`).
- **Limits**: public or named constants in the concerned services (see README table). Any truncated response carries a dedicated flag (`truncated`, `nodesTruncated`, `seqScansTruncated`, `warningsTruncated`, `foreignKeyWarningsTruncated`, `unusedIndexesTruncated`, `rootCausesTruncated`, `lineTruncated`) and an exact total counter.
- **Logs**: SLF4J only. `dev.springlens` at `INFO`, root `WARN` on stderr. Log reading errors in `EndpointTraceService`, `EndpointLogTraceService` and `EndpointDiagnosisService` (via `LogWindowCapture`) are captured in `log.warn` and exposed in the `log.error` JSON node without failing the HTTP result; snapshot errors, however, are propagated before the target call.

## Tests

- 40 classes, 450 tests: JUnit Jupiter, AssertJ, Mockito (inline mock maker, auto-attach: the `Mockito is currently self-attaching` and `Sharing is only supported...` warnings at Maven startup are normal), `com.sun.net.httpserver.HttpServer` on `127.0.0.1:0` for HTTP clients, plus one Spring context test (`HttpClientConfigTest`) that logs a benign `No tool methods found` WARN.
- `WARN`/`ERROR` logs emitted on stderr during `mvn test` (failed simulated rollback, impossible logger restoration, unexpected exception in `ToolResultsTest`) are **expected** by tested scenarios.
- To test JDBC without a database, mock `ConnectionFactory` (interface of `ReadOnlyJdbcExecutor`) and/or `Connection`/`Statement`/`ResultSet`; verify `setReadOnly(true)`, `setAutoCommit(false)`, `rollback()`, `close()`.
- To test HTTP, build a `RestClient` with `JdkClientHttpRequestFactory` + `HttpClient` configured `Redirect.NEVER`, and pass `new LocalhostGuard(false)`.
- After adding a tool, a parameter, an error code or a limit, update `McpToolsConfigTest` (input schema), `docs/TOOLS.md`, `docs/SECURITY.md`, `README.md` and examples if necessary. `mvn javadoc:javadoc` must remain without warnings.

## Pitfalls

- Do not add a `spring.ai.mcp.server.protocol` property in `application.yml`: the historical STDIO handshake is the desired default behavior. `SPRING_AI_MCP_SERVER_PROTOCOL=MODERN` is a documented option for recent clients only.
- `/actuator/env`: `ContextInspectionService` masks sensitive keys **before** delegating to projectors (and `EnvProjector` re-masks by key/text), so a filter looking for a secret value does not reveal its presence. The returned block contains the original filter in `filter` (tests only compare `properties`/`matchedCount`).
- `DbSchemaAnalyzer.supportsForeignKey`: an index supports a composite FK if its **first** key columns exactly contain the FK columns (N columns, order irrelevant), whether the index is unique or not, valid and non-partial. A mixed index `(a, b, expression)` supports `(a, b)`; `INCLUDE` columns and expressions do not count as key columns.
- `ExplainPlanSynthesizer`: `rowsScanned` = sum of `Actual Rows * Actual Loops` on read nodes (`Seq Scan`, `Index Scan`, `Index Only Scan`, `Bitmap Heap Scan`, `Tid Scan`, `Tid Range Scan`, `Sample Scan`, `Foreign Scan`); buffers come from the root node (`Shared Hit Blocks`, etc.); `nodes`, `seqScans` and `warnings` are capped at 100 (`nodesTruncated`, `seqScansTruncated`, `warningsTruncated`), while `nodeCount` and `seqScanCount` cover the whole tree. `IndexSuggestionService` reads `seqScanCount` (fallback: `seqScans` size) and propagates flags. `analyze=true` without `Execution Time` is treated as estimation only.
- **Multi-DBMS support**: `DatabaseDialect` is resolved once at startup by `DatabaseDialectResolver` from `SPRINGLENS_DATABASE` (`auto` by default) and the `SPRINGLENS_DB_URL` scheme (PostgreSQL when no URL is set); an explicit value contradicting the scheme fails startup (`INVALID_JDBC_URL`), an unknown value gives `UNSUPPORTED_DB`. `LocalhostGuard` delegates URL syntax to the dialect of the URL scheme (`parseJdbcUrl`: single host, port, no credentials/fragment, dialect-specific forbidden parameters such as MySQL `allowLoadLocalInfile`/`autoDeserialize` or Oracle `TNS_ADMIN`), refuses a URL of another dialect than the configured one (`INVALID_JDBC_URL`), then decides on the host itself (`NON_LOCALHOST_DB_BLOCKED` unless `SPRINGLENS_ALLOW_NON_LOCALHOST=true`). Oracle accepts only thin URLs (EZConnect, `host:port:SID`, single-`HOST` TNS descriptor); TNS aliases and LDAP naming are refused. The MySQL, MariaDB and Oracle drivers are optional runtime dependencies packaged in the JAR (`includeOptional`). **The services (`SqlExplainService`, `DbSchemaService`, `DbStatsService`, `DbActivityService`, `TopQueriesService`, `ReadOnlySqlValidator`) still use PostgreSQL SQL and are not yet wired to the dialect**; Oracle `EXPLAIN PLAN` writes `PLAN_TABLE` (`explainWritesPlanTable()`), which the executor must account for when it is wired.
- `SchemaRenderer`: `foreignKeyWarnings` is capped at `MAX_FK_WARNINGS` (200) with `foreignKeyWarningsTruncated`; `counts.foreignKeysWithoutIndex` remains exact. `DbStatsService` caps unused indexes at `MAX_UNUSED_INDEXES` (200) with `unusedIndexesTruncated` (included in `truncated`) and exact counters `counts.unusedIndexes`/`unusedIndexesReturned`.
- `EndpointDiagnosisService`: `logs.rootCauses` truncates each summary to `MAX_ROOT_CAUSE_SUMMARY_CHARS` (300); `logs.rootCausesTruncated` is `true` if a summary exceeds this limit or if more than `MAX_ROOT_CAUSES` distinct causes exist.
- `SecretMasker.maskNode` recursively masks text values (nested objects/tables) without mutating the entry; `HeadersParser` refuses any control character (`< 0x20` and `0x7f`, including tabulation) in a header value. `ReadOnlySqlValidator` also refuses qualified functions (`pg_catalog.pg_sleep(...)`) and `set_config`/advisory locks.
- `SchemaSnapshotLoader` loads FKs via `pg_constraint`/`pg_attribute` and `unnest(con.conkey, con.confkey) WITH ORDINALITY`: target columns are ordered by position (not alphabetical sorting, homonymous tables distinguished by table). `ConditionsProjector` filters on the full message before truncating the displayed message; `FlywayProjector` falls back to `root.flywayBeans` if `contexts` provides no exploitable migration.
- `SqlLogParser` recognizes the Boot format `PID --- [app] [thread] logger : msg`, the format `LEVEL [thread] logger - msg`, Hibernate (`org.hibernate.SQL`, multi-line, legacy prefix `Hibernate: `), datasource-proxy `Query:[...]` (ignored `Params:`/`Name:`/`Time:` lines), `Executing prepared SQL statement [...]`, `Executing SQL statement [...]` and `Slow query took ... [...]`. SQL comments and literals are removed/normalized (`?`) by `SqlNormalizer` before aggregation.
- `debug_burst` only accepts `DEBUG` or `TRACE` for `level`; `restoreLogger` compares the read level to the original value (including `null` for "inherited") and not to the requested level.
- `DbActivityService`: the returned SQL is normalized (`?`) then truncated to 2,000 characters and deliberately **not** remasked by `SecretMasker` (masking after normalization would destroy the `?`, e.g. `token = ?`); only session metadata is masked. Do not "fix" this choice.
- `LoggersInspectionService`: do not apply `SecretMasker.maskNode` to the `/loggers` tree (a logger name containing `token` would mask its entire descriptor); names are individually masked/truncated.
- `TargetHttpClientTest`/`ActuatorClientTest` tests use `HttpServer`: `HEAD` with `sendResponseHeaders` produces a benign JDK warning (`being invoked with a content length for a HEAD request`).
- **OAuth2 pitfalls**: `TargetHttpClient.prepare` must stay network-free (existing tests assert it); token acquisition happens in `prepareAuthorization` (bound to the `PreparedRequest` and reused by `execute`) or directly in `execute`/`call` when no preflight ran. `ActuatorClient.prepareAuthorization()` stores the token for the current thread and relies on `clearPreparedAuthorization()` in a `finally` (`BurstDebugService`) so no provider refresh/browser flow occurs inside `TraceCoordinator`. The token server is validated by `LocalhostGuard` at startup and per call; remote Keycloak requires `SPRINGLENS_ALLOW_NON_LOCALHOST=true` **and** `https://` (plaintext HTTP is accepted only for `localhost`/`127.0.0.1`). The loopback callback listener (`127.0.0.1`, explicit port) must be closed in a `finally` on every path, and callback responses must be sent before completing exceptionally so the browser gets the page. PKCE is S256 only; `state` is compared in constant time. `DesktopBrowserLauncher` redirects child stdout/stderr to discard. `application.yml` sets `spring.ai.mcp.server.request-timeout: 180s` to exceed the default 120s authorization timeout. `SetupDiagnosisServiceTest` expects 16 checks (including `oauth2`).
- At startup, Spring AI emits on stderr `WARN o.s.a.m.a.p.tool.SyncMcpToolProvider - No tool methods found in the provided tool objects: []`: this is auto-configuration noise, the 15 tools are properly exposed by the `McpToolsConfig` `ToolProvider` bean (verifiable with `tools/list`).
- `JsonNode.asString()` replaces the old `asText()` of Jackson 2; `JsonNode.properties()` returns a `Collection<Map.Entry<String, JsonNode>>`.

## Unnegotiable Rules (Updated)

All Javadoc, comments, documentation files (`README.md`, `CLAUDE.md`, `docs/*.md`, `examples/prompts.md`) and user responses must be in **English**. Tool descriptions and parameters (the `@Tool`/`@ToolParam` annotations) were already in English.

Running `mvn javadoc:javadoc` must pass without warnings (`doclint=all`). After adding a tool, a parameter, an error code or a limit, update `McpToolsConfigTest` (input schema), `docs/TOOLS.md`, `docs/SECURITY.md`, `README.md` and examples if necessary. `mvn javadoc:javadoc` must remain without warnings.