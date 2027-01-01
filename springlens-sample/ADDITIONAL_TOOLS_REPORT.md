# SpringLens Sample — Additional Tools Report

- **Date:** 2027-01-01
- **Target:** `springlens-sample` (Spring Boot 4.2.1, Java 21, profile `postgres`, PostgreSQL 16)
- **Tooling:** SpringLens MCP server 0.1.0
- **Companion document:** [`HEALTH_REPORT.md`](HEALTH_REPORT.md) covers 12 of the 15 SpringLens tools (`diagnose_setup`, `trace_endpoint_sql`, `diagnose_endpoint`, `explain_sql_query`, `suggest_indexes`, `inspect_db_schema`, `inspect_db_stats`, `inspect_db_activity`, `inspect_top_queries`, `inspect_actuator_metrics`, `inspect_threads`, `inspect_loggers`).

This document covers the **three remaining SpringLens tools** exercised against the running sample:

1. `inspect_spring_context`
2. `trace_endpoint_logs`
3. `debug_burst`

All results below were captured live from the running sample.

---

## 1. `inspect_spring_context`

**Purpose:** inspect the Spring application context through Actuator: beans, auto-configuration conditions, HTTP mappings, environment properties and Flyway migrations.

**Parameters:**

| Parameter | Required | Description |
|---|---|---|
| `section` | yes | `beans`, `conditions`, `mappings`, `env` or `flyway` |
| `filter` | no | case-insensitive substring applied to the projected entries |

### 1.1 HTTP mappings — `section="mappings"`, `filter="/api/"`

- `totalCount = 40`, `matchedCount = 14`, `count = 14`, `truncated = false`

| Method | Path | Handler |
|---|---|---|
| GET | `/api/health` | `HealthController#health()` |
| GET | `/api/ready` | `HealthController#readiness()` |
| POST | `/api/users` | `UserController#createUser(String, String, String)` |
| GET | `/api/users` | `UserController#getAllUsers()` |
| GET | `/api/users/search` | `UserController#getUserByEmail(String)` |
| PATCH | `/api/users/{userId}/status` | `UserController#updateUserStatus(Long, String)` |
| DELETE | `/api/users/{userId}` | `UserController#deleteUser(Long)` |
| POST | `/api/products` | `ProductController#createProduct(String, String, String, Double, Integer, Long)` |
| GET | `/api/products/search` | `ProductController#getProductBySku(String)` |
| GET | `/api/products/category` | `ProductController#getProductsByCategory(String)` |
| GET | `/api/products/expensive` | `ProductController#getExpensiveProducts(Double)` |
| GET | `/api/products/with-owners` | `ProductController#getProductsWithOwnerNames()` |
| PATCH | `/api/products/{productId}/price` | `ProductController#updateProductPrice(Long, Double)` |
| DELETE | `/api/products/{productId}` | `ProductController#deleteProduct(Long)` |

**Analysis:** 14 sample endpoints are exposed (plus 26 Spring Boot / Actuator mappings). The handler signatures visible here confirm that 12 of the 14 endpoints rely on `@RequestParam` / `@PathVariable` parameters, consistent with the parameter-name issue reported in `HEALTH_REPORT.md`.

### 1.2 Beans — `section="beans"`, `filter="sample"`

- `totalCount = 377`, `matchedCount = 8`, `count = 8`

| Bean | Type | Scope | Dependencies |
|---|---|---|---|
| `sampleApplication` | `dev.springlens.sample.SampleApplication` | singleton | — |
| `healthController` | `dev.springlens.sample.controller.HealthController` | singleton | — |
| `userController` | `dev.springlens.sample.controller.UserController` | singleton | `userService` |
| `productController` | `dev.springlens.sample.controller.ProductController` | singleton | `productService` |
| `userService` | `dev.springlens.sample.service.UserService$$SpringCGLIB$$0` | singleton | `userRepository` |
| `productService` | `dev.springlens.sample.service.ProductService$$SpringCGLIB$$0` | singleton | `productRepository`, `userRepository` |
| `userRepository` | `dev.springlens.sample.repository.UserRepository` | singleton | JPA named-queries / shared EntityManager / mapping context |
| `productRepository` | `dev.springlens.sample.repository.ProductRepository` | singleton | JPA named-queries / shared EntityManager / mapping context |

**Analysis:** clean layered structure (Controller → Service → Repository). Both services are proxied (`$$SpringCGLIB$$0`), consistent with `@Transactional` on the service classes.

### 1.3 Environment — `section="env"`, `filter="spring.datasource"`

- `activeProfiles = ["postgres"]`, `defaultProfiles = ["default"]`
- `totalCount = 140`, `matchedCount = 8`, `count = 8`

| Property | Value | Source |
|---|---|---|
| `spring.datasource.url` | `jdbc:postgresql://localhost:5432/springlens_sample` | `application-postgres.yml` (active profile) |
| `spring.datasource.username` | `sample_app` | `application-postgres.yml` |
| `spring.datasource.password` | `***MASKED***` | `application-postgres.yml` |
| `spring.datasource.driver-class-name` | `org.postgresql.Driver` | `application-postgres.yml` |
| `spring.datasource.url` | `jdbc:h2:mem:testdb;MODE=PostgreSQL` | `application.yml` (default profile) |
| `spring.datasource.username` | `sa` | `application.yml` |
| `spring.datasource.password` | `***MASKED***` | `application.yml` |
| `spring.datasource.driver-class-name` | `org.h2.Driver` | `application.yml` |

**Analysis:** the profile-specific PostgreSQL configuration overrides the base H2 configuration. SpringLens masks both `password` values as `***MASKED***` before filtering/returning, while non-sensitive values remain visible because `management.endpoint.env.show-values=always` is set.

### 1.4 Auto-configuration conditions — `section="conditions"`

- Default call: `positiveMatches` and `negativeMatches` are each capped at 100 (`truncated = true`), while `counts` remains exact.
- `filter="DataSource"`: `counts = { positive: 26, negative: 14 }`
  - Positive example: `@ConditionalOnBean (types: javax.sql.DataSource ...) found bean 'dataSource' ...`
  - Negative example: `EmbeddedDataSource spring.datasource.url is set`
- `filter="JpaRepositories"`: `counts = { positive: 3, negative: 1 }`
  - Positive examples: `@ConditionalOnClass found required class 'org.springframework.data.jpa.repository.JpaRepository'`, `@ConditionalOnBooleanProperty (spring.data.jpa.repositories.enabled=true) matched`
- `filter="H2"`: no matches (`0/0`) under the active `postgres` profile (H2 console disabled in `application-postgres.yml`).
- `filter="Flyway"`: no matches — the sample has no Flyway dependency, which explains the `actuator.flyway` WARN in `diagnose_setup`.

### Example prompts

```text
Inspect the /api/ HTTP mappings with inspect_spring_context (section="mappings") and list every endpoint with its handler method.
```

```text
Inspect the beans whose name contains "sample" and describe their dependencies and scopes.
```

```text
Inspect spring.datasource environment properties; identify which values come from the active profile and which values are masked.
```

```text
Inspect auto-configuration conditions filtered on "DataSource" and explain why the embedded H2 datasource is not used.
```

```text
Inspect the Flyway section with inspect_spring_context and explain why the Flyway Actuator endpoint is unavailable.
```

**Note:** `section="flyway"` requires `/actuator/flyway`; since the sample has no Flyway dependency and the endpoint returns 404, SpringLens reports `ACTUATOR_ENDPOINT_NOT_FOUND` for this section.

---

## 2. `trace_endpoint_logs`

**Purpose:** call an endpoint and return the new log entries written to the target log file during the call (snapshot → HTTP call → delta read), without changing any logger level.

**Parameters:** `method`, `path`, optional `headersJson`, `body`, `levelFilter` (`TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR`, `FATAL`), `loggerFilter`, `includeStackTrace`.

### 2.1 `GET /api/users` (no level filter)

- `httpStatus = 200`, `durationMs = 11`
- `totalCount = 1`, `matchedCount = 1`
- `counts = { trace: 0, debug: 1, info: 0, warn: 0, error: 0, other: 0 }`
- `log.linesRead = 9`, `truncated = false`

| Level | Logger | Message |
|---|---|---|
| DEBUG | `org.hibernate.SQL` | *(empty first line — the formatted SQL spans the following continuation lines)* |

**Analysis:** only Hibernate SQL logging is emitted at DEBUG during the request, because the sample's service classes log at DEBUG for certain operations while `dev.springlens.sample` is configured at INFO. The multi-line formatted SQL body is attached as continuation lines of the entry.

### 2.2 `GET /api/health` with `levelFilter="INFO"`

- `httpStatus = 200`, `levelFilter = INFO`
- `totalCount = 1`, `matchedCount = 1`
- `counts = { trace: 0, debug: 0, info: 1, warn: 0, error: 0, other: 0 }`

| Level | Logger | Message |
|---|---|---|
| INFO | `d.s.sample.controller.HealthController` | `Health check requested` |

**Analysis:** the level filter works as a minimum severity filter (`INFO` matches INFO and above) and returns the application INFO log while excluding the DEBUG SQL line.

### Example prompts

```text
Call GET /api/users with trace_endpoint_logs (no level filter) and list the captured entries with their level, logger and message.
```

```text
Call GET /api/health with trace_endpoint_logs and levelFilter="INFO"; show the matching entries and how many DEBUG lines were excluded.
```

```text
Trace GET /api/users with trace_endpoint_logs, loggerFilter="hibernate", and count the captured SQL log entries.
```

---

## 3. `debug_burst`

**Purpose:** temporarily raise a logger to `DEBUG` or `TRACE`, call an endpoint, capture the new log lines, then restore and verify the original logger level.

**Parameters:** `loggerName`, `level` (`DEBUG` or `TRACE` only), `method`, `path`, optional `headersJson`.

**Safety invariant verified:** the response always includes `originalConfiguredLevel`, `originalEffectiveLevel`, `levelRestored` and `restoreAttempts`; restoration is performed in a `finally` block.

### 3.1 Raising an application logger — `loggerName="dev.springlens.sample"`, `level="DEBUG"`, `GET /api/health`

- `httpStatus = 200`
- `originalConfiguredLevel = "INFO"`, `originalEffectiveLevel = "INFO"`, `requestedLevel = "DEBUG"`
- `lineCount = 1`
- Captured line:
  ```text
  2027-01-01T19:38:07.377+01:00  INFO 5936 --- [springlens-sample] [http-nio-8080-exec-5] d.s.sample.controller.HealthController   : Health check requested
  ```
- `levelRestored = true`, `restoreAttempts = 1`

**Analysis:** the logger was switched from INFO to DEBUG, the call captured the application INFO event, and the original INFO level was restored and verified in one attempt.

### 3.2 Capturing SQL — `loggerName="org.hibernate.SQL"`, `level="DEBUG"`, `GET /api/users`

- `httpStatus = 200`, `durationMs = 60`
- `originalConfiguredLevel = "DEBUG"`, `originalEffectiveLevel = "DEBUG"`, `requestedLevel = "DEBUG"`
- `lineCount = 9`
- Captured lines (formatted SQL):
  ```text
  2027-01-01T19:38:28.139+01:00 DEBUG 5936 --- [springlens-sample] [http-nio-8080-exec-6] org.hibernate.SQL                        :
      /* <criteria> */ select
          u1_0.id,
          u1_0.created_at,
          u1_0.email,
          u1_0.name,
          u1_0.status
      from
          users u1_0
  ```
- `levelRestored = true`, `restoreAttempts = 1`

**Analysis:** `org.hibernate.SQL` was already configured at DEBUG in the sample, so the original and requested levels match; the burst still captures the SQL lines emitted during the call and confirms no level drift (`levelRestored = true`). On a logger configured at INFO, `debug_burst` raises it and restores it.

### Example prompts

```text
Temporarily set the logger dev.springlens.sample to DEBUG, call GET /api/health with debug_burst, show the captured log lines, and confirm the original INFO level was restored.
```

```text
Use debug_burst on org.hibernate.SQL at DEBUG for GET /api/users, summarize the SQL captured, and verify levelRestored and restoreAttempts.
```

```text
Use debug_burst on org.hibernate.type.descriptor.sql.BasicBinder at TRACE for GET /api/users; explain the captured bind parameters and confirm the original level was restored.
```

---

## 4. Summary

| Tool | Main parameters used | Key result | Status |
|---|---|---|---|
| `inspect_spring_context` | `section`, `filter` | 377 beans, 40 mappings (14 under `/api/`), env values with masked secrets, auto-configuration conditions | ✅ Working |
| `trace_endpoint_logs` | `method`, `path`, `levelFilter` | Captures new log entries per call (DEBUG Hibernate SQL, INFO application log) | ✅ Working |
| `debug_burst` | `loggerName`, `level`, `method`, `path` | Captures log/SQL lines during a targeted call and restores original level (`levelRestored=true`) | ✅ Working |

### Known caveats

- `inspect_spring_context` `flyway` section returns `ACTUATOR_ENDPOINT_NOT_FOUND` because the sample has no Flyway dependency and `/actuator/flyway` is not exposed.
- `inspect_spring_context` `conditions` is capped at 100 positive + 100 negative matches per call (`truncated=true`); use `filter` to narrow results.
- `trace_endpoint_logs` and `debug_burst` rely on the shared log file (`/tmp/springlens-sample.log`); parallel traffic on the target can add unrelated lines (SpringLens serializes its own window tools but not external traffic).
- `debug_burst` only accepts `DEBUG` or `TRACE` and always restores the original configured level, including `null` (inherited).
