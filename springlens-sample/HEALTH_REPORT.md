# SpringLens Sample — Global Health Report

- **Date:** 2027-01-01
- **Target:** `springlens-sample` (Spring Boot 4.2.1, Java 21, profile `postgres`, PostgreSQL 16)
- **Tooling:** SpringLens MCP server 0.1.0 (target `http://localhost:8080`, Actuator exposed)
- **Scope:** `diagnose_setup`, `inspect_actuator_metrics`, `inspect_threads`, `inspect_loggers`, `trace_endpoint_sql`, `diagnose_endpoint`, `inspect_db_schema`, `inspect_db_stats`, `inspect_db_activity`, `inspect_top_queries`, `explain_sql_query`, `suggest_indexes`

---

## Overall verdict: 🟡 UP at infrastructure level, DEGRADED functionally

The infrastructure and runtime are healthy (Actuator `UP`, PostgreSQL `UP`, memory/GC/threads OK, Hikari pool OK), but the application has:

- one **blocking functional defect**: several parameterized endpoints return **HTTP 500**;
- one **performance defect**: an **N+1** query pattern on `GET /api/products/with-owners`;
- one **schema warning**: the foreign key `products.owner_id` has no supporting index.

`diagnose_setup` result: **14 OK, 1 WARN, 0 FAIL** (the only WARN is the missing Flyway Actuator endpoint).

---

## 1. Infrastructure & Runtime

| Item | Value | Status |
|---|---|---|
| Process | Java 21, Spring Boot 4.2.1, `postgres` profile | ✅ |
| `/actuator/health` | `UP` — `db` (PostgreSQL) UP, `diskSpace` UP (~245 GB free), `ping` / `liveness` / `readiness` / `ssl` UP | ✅ |
| `/api/ready` | `{"database":"connected","ready":"true"}` | ✅ |
| `diagnose_setup` | 14 OK / 1 WARN / 0 FAIL — URLs, Actuator, log file, DB connection and `pg_stat_statements` all OK | ✅ (Flyway WARN) |
| JVM memory | `jvm.memory.used` ≈ 162 MiB (169,828,440 bytes); process RSS ≈ 337 MB | ✅ |
| GC | 3 pauses, 0.04 s total, max 27 ms | ✅ |
| CPU | process 0 %, system ≈ 46 % | ✅ |
| Threads | 24 threads: 7 RUNNABLE, 11 WAITING, 6 TIMED_WAITING, **0 BLOCKED, 0 deadlocks** | ✅ |
| Hikari pool | `active=0`, `pending=0`, `timeout=0` | ✅ |
| Logs | log file active (41 KB), `logback.events=135`, 12 configured loggers, ROOT level `WARN` | ✅ |

Notable logger levels: `dev.springlens.sample=INFO`, `org.hibernate.SQL=DEBUG`, `org.hibernate.type.descriptor.sql.BasicBinder=TRACE` (very verbose; acceptable for development only).

The only `diagnose_setup` warning is `actuator.flyway` (HTTP 404, `ACTUATOR_ENDPOINT_NOT_FOUND`): the sample has no Flyway dependency. This is expected but reflects the lack of versioned schema migrations.

---

## 2. HTTP & Functional Health

| Endpoint | HTTP | SQL queries | Finding |
|---|---:|---:|---|
| `GET /api/health`, `GET /api/ready` | 200 | 0 | OK |
| `GET /api/users` | 200 | 1 | OK |
| `GET /api/products/with-owners` | 200 | **5** | ⚠️ **N+1**: `select ... from users where id = ?` executed 4 times per call |
| `GET /api/products/expensive?minPrice=100` | **500** | 0 | ❌ Confirmed during this analysis: `IllegalArgumentException: Name for argument ... -parameters flag` |
| `GET /api/products/category`, `/search`, `GET /api/users/search` | **500** | 0 | ❌ Same root cause (confirmed earlier) |

### Error root cause

```text
java.lang.IllegalArgumentException: Name for argument of type [java.lang.Double] not specified,
and parameter name information not available via reflection.
Ensure that the compiler uses the '-parameters' flag.
```

The sample imports only the Spring Boot BOM (not `spring-boot-starter-parent`), so `maven-compiler-plugin` compiles without `-parameters`. Every `@RequestParam` / `@PathVariable` without an explicit name fails at runtime. By the same mechanism, the `POST`, `PATCH` and `DELETE` endpoints of the sample are also at risk.

### HTTP metrics

`http.server.requests`: 58 requests, 2.23 s cumulative, max 230 ms. Before the diagnostic test, tags only contained `200` and `404` (404s came from `diagnose_setup` probing `/actuator/flyway`). The diagnostic test added one `500`. The defect is therefore **latent whenever a parameterized endpoint is called**.

### Top SQL queries

Clean measurement window (after `pg_stat_statements` reset, 5 calls to `GET /api/users` + 5 calls to `GET /api/products/with-owners`):

| Normalized query | Calls | Total (ms) | Mean (ms) | Rows |
|---|---:|---:|---:|---:|
| `select ... from users u1_0 where u1_0.id = ?` | **20** | 0.301 | 0.015 | 20 |
| `select ... from products p1_0` | 5 | 0.123 | 0.025 | 40 |
| `select ... from users u1_0` | 5 | 0.096 | 0.019 | 20 |

Absolute times are negligible on 8/4 rows, but the **call ratio** is structural: 5 product requests produce 5 product scans + **20 single-row owner lookups** (4 distinct owners × 5 calls), i.e. the 1 + N pattern. It will grow with the number of distinct owners.

---

## 3. Database & Schema Health

| Item | Finding | Status |
|---|---|---|
| Engine | PostgreSQL 16 on `localhost:5432`, database `springlens_sample`, MCP role `springlens_ro` (read-only), `pg_stat_statements` active | ✅ |
| Tables | `public.users` (4 rows), `public.products` (8 rows), 0 dead tuples, analyzed | ✅ |
| Referential integrity | 1 FK `products.owner_id → users.id`, **no supporting index** → `MISSING_FK_INDEX` | ⚠️ |
| Indexes | `users_pkey`, `users_email_key`, `idx_status`; `products_pkey`, `products_sku_key`, `idx_category`, `idx_price` | ✅ |
| Unused indexes (short window) | `idx_category`, `idx_price`, `idx_status`, `products_pkey`, `products_sku_key`, `users_email_key` — `droppable=true` only for `idx_category`, `idx_price`, `idx_status` | ℹ️ re-measure later |
| `explain_sql_query` / `suggest_indexes` | `SELECT * FROM products WHERE owner_id = 1` → Seq Scan (cost 10.62), suggestion `products(owner_id)` (confidence low, no DDL executed) | ⚠️ confirms missing index |
| Schema management | `ddl-auto: create-drop` + `data.sql`, no Flyway → **ephemeral schema** (dropped on shutdown) | ⚠️ `actuator.flyway` WARN |
| Activity | 0 active sessions, 0 `idle in transaction`, 0 blocking edges; ~10 idle Hikari connections (normal, excluded by the tool) | ✅ |

Notes:

- Actual unique-constraint index names are `users_email_key` and `products_sku_key`, not `idx_email` / `idx_sku` as stated in the documentation. Uniqueness is enforced; there are no duplicate indexes.
- The "unused indexes" reading is not actionable yet: the measurement window is very short, and several endpoints that would exercise these indexes currently fail before reaching SQL because of the missing `-parameters` flag.
- The missing index on `products.owner_id` is confirmed by three independent signals: `inspect_db_schema` (`foreignKeysWithoutIndex = 1`), `explain_sql_query` (Seq Scan with a filter on `owner_id`), and `suggest_indexes` (proposal `products(owner_id)`).
- `products(owner_id)` matters for joins and for parent row updates/deletes; it is complementary to fixing the N+1 pattern with `JOIN FETCH` / `@EntityGraph`.

---

## 4. Domain Scorecard

| Domain | Rating | Summary |
|---|---|---|
| Runtime / JVM | ✅ Healthy | memory, GC, threads, CPU and pool OK |
| HTTP availability | ✅ Healthy | health and readiness probes UP |
| API functionality | 🔴 Degraded | 4 GET endpoints return 500; POST/PATCH/DELETE at risk |
| SQL performance | 🟠 Needs fix | N+1 on `with-owners` (5 queries per call, 4 owner lookups) |
| Database | 🟠 Fair with caveats | FK without index, ephemeral `create-drop` schema, statistics OK |
| Observability | 🟡 Good | Actuator, metrics and logs OK; expected Flyway WARN |

---

## 5. Prioritized Action Plan

### P0 — Critical

1. **Fix the HTTP 500 responses on parameterized endpoints**
   - Add the compiler flag in `springlens-sample/pom.xml`:
     ```xml
     <plugin>
       <groupId>org.apache.maven.plugins</groupId>
       <artifactId>maven-compiler-plugin</artifactId>
       <configuration>
         <parameters>true</parameters>
       </configuration>
     </plugin>
     ```
     (or inherit from `spring-boot-starter-parent`, or explicitly name every `@RequestParam` / `@PathVariable`).
   - Rebuild and revalidate the 4 failing GET endpoints plus `POST`, `PATCH` and `DELETE` endpoints.

2. **Fix the N+1 on `/api/products/with-owners`**
   - Fetch owners in a single query, for example:
     ```java
     @EntityGraph(attributePaths = "owner")
     List<Product> findAll();
     ```
     or a `JOIN FETCH` query.
   - Validate with `trace_endpoint_sql`: `sqlCount` should drop from 5 to 1 and `nPlusOneAlerts` should be empty.

3. **Create the missing FK index** (through a migration):
   ```sql
   CREATE INDEX idx_products_owner_id ON public.products (owner_id);
   ```
   - Validate with `inspect_db_schema`: `counts.foreignKeysWithoutIndex` must go from 1 to 0.

### P1 — Important

4. **Replace `create-drop` + `data.sql` with Flyway migrations**
   - Makes the schema and the `idx_products_owner_id` index persistent and versioned.
   - Removes the last `diagnose_setup` WARN (`actuator.flyway`).

5. **Re-measure after the endpoint fixes**
   - Generate realistic traffic, then re-run `inspect_db_stats` and `inspect_top_queries` before making any index decision.

### P2 — Optimization & hygiene

6. **Review unused indexes** (`idx_category`, `idx_price`, `idx_status`) only after real workload measurement; constraint-backed indexes (`products_pkey`, `products_sku_key`, `users_pkey`, `users_email_key`) are not droppable.
7. **Reduce log verbosity outside development** (`BasicBinder=TRACE`).
8. **Externalize DB credentials** from `opencode.json` (e.g. `{env:...}`) outside local development; the `springlens_ro` role is already restricted to read-only (`default_transaction_read_only = on`, `GRANT SELECT` only).

---

## 6. Evidence Summary

- `diagnose_setup`: 14 OK / 1 WARN / 0 FAIL, status `WARN`
- `/actuator/health`: `UP` (db, diskSpace, ping, liveness, readiness, ssl)
- `inspect_threads`: 24 threads, 0 blocked, 0 deadlocks
- `inspect_actuator_metrics`: 68 metric names, JVM/GC/Hikari/HTTP values healthy
- `trace_endpoint_sql`: `with-owners` → 5 SQL, N+1 alert (4 executions); 4 parameterized GET endpoints → HTTP 500, 0 SQL
- `inspect_db_schema`: 2 tables, 1 FK, `foreignKeysWithoutIndex = 1`, `MISSING_FK_INDEX`
- `inspect_db_stats`: `users` 4 live tuples, `products` 8 live tuples, 0 dead tuples; 6 indexes with 0 scans in the short window
- `inspect_top_queries`: 20 owner lookups for 5 `with-owners` calls
- `inspect_db_activity`: 0 active / idle-in-transaction sessions, 0 blocking edges
