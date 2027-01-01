# SpringLens Sample — `trace_endpoint_sql` Report

- **Date:** 2027-01-01
- **Target:** `springlens-sample` (Spring Boot 4.2.1, Java 21, profile `postgres`, PostgreSQL 16)
- **Tooling:** SpringLens MCP server 0.1.0
- **Companion documents:**
  - [`HEALTH_REPORT.md`](HEALTH_REPORT.md) — global health analysis
  - [`ADDITIONAL_TOOLS_REPORT.md`](ADDITIONAL_TOOLS_REPORT.md) — `inspect_spring_context`, `trace_endpoint_logs`, `debug_burst`

This document focuses on the **`trace_endpoint_sql`** tool and records the live results captured against the running sample.

---

## 1. Purpose & How It Works

`trace_endpoint_sql` calls one endpoint on the target Spring Boot application and reports the **new SQL logged between the log position taken just before the call and just after it**.

Sequence performed by SpringLens:

1. Validate method, path, headers and body **before any side effect**.
2. Acquire the shared trace lock (serializes the log-window tools).
3. Snapshot the target log file position.
4. Execute the HTTP request on the target.
5. Wait for log output to settle and read only the new bytes.
6. Extract SQL statements from the new log lines, normalize them (string/number literals replaced by `?`, lowercase, collapsed whitespace), aggregate identical statements and flag N+1 patterns.

Response fields:

| Field | Description |
|---|---|
| `method`, `path` | Request that was traced |
| `httpStatus`, `durationMs` | HTTP result and round-trip duration |
| `sqlCount` | Total SQL statements logged during the call |
| `distinctQueryCount` | Number of distinct normalized queries |
| `nPlusOneThreshold` | Repetition threshold for N+1 alerts (`3`) |
| `nPlusOneAlerts[]` | Normalized queries executed more than `3` times, with exact `count` |
| `queries[]` | Distinct normalized queries with `sql` and `count` |
| `log` | Log-reading metadata (lines read, warnings, truncation) |
| `responsePreview`, `responsePreviewTruncated` | Bounded preview of the HTTP response body |

### Parameters

| Parameter | Required | Description |
|---|---|---|
| `method` | yes | HTTP method: `GET`, `HEAD`, `OPTIONS` or `POST` |
| `path` | yes | Relative path starting with `/`, including optional query string (e.g. `/api/products?page=0`) |
| `headersJson` | no | Optional JSON object of request headers with scalar values; header values are never logged or returned |
| `body` | no | Optional raw request body, allowed only with `POST` (max 64 KiB) |

### Constraints & Safety

- Only `GET`, `HEAD`, `OPTIONS` and explicitly requested `POST` are allowed; no redirects are followed, no response headers are returned.
- Requires `SPRINGLENS_LOG_FILE` to point to the target's log file, and the target must log SQL to that file (`org.hibernate.SQL=DEBUG` with `logging.file.name` in this sample).
- Literals are normalized to `?`; raw parameter values are never reported.
- Avoid parallel traffic on the target while tracing: external log lines can fall inside the capture window.
- N+1 detection triggers when a normalized query is executed **more than 3 times** (`count > 3`).

---

## 2. Live Results — All Sample GET Endpoints

| Endpoint | HTTP | Duration (ms) | SQL count | Distinct queries | N+1 alert |
|---|---:|---:|---:|---:|---|
| `GET /api/health` | 200 | 503 | 0 | 0 | — |
| `GET /api/ready` | 200 | 16 | 0 | 0 | — |
| `GET /api/users` | 200 | 256 | 1 | 1 | — |
| `GET /api/products/with-owners` | 200 | 75 | **5** | 2 | ⚠️ **Yes (count = 4)** |
| `GET /api/products/expensive?minPrice=100` | **500** | 154 | 0 | 0 | — |
| `GET /api/products/category?category=Electronics` | **500** | 44 | 0 | 0 | — |
| `GET /api/products/search?sku=SKU-001` | **500** | 15 | 0 | 0 | — |
| `GET /api/users/search?email=alice@example.com` | **500** | 26 | 0 | 0 | — |

> Durations on the first calls (`/api/health`, `/api/users`) include JVM/JIT and connection warm-up; they are not representative of steady-state latency.

---

## 3. SQL Captured per Endpoint

### 3.1 `GET /api/users` — 200 OK, 1 SQL query

```sql
select u1_0.id, u1_0.created_at, u1_0.email, u1_0.name, u1_0.status
from users u1_0
```

Single query, no repetition, no N+1 alert.

### 3.2 `GET /api/products/with-owners` — 200 OK, 5 SQL queries, N+1

| Normalized query | Count |
|---|---:|
| `select p1_0.id, p1_0.category, p1_0.name, p1_0.owner_id, p1_0.price, p1_0.quantity, p1_0.sku from products p1_0` | 1 |
| `select u1_0.id, u1_0.created_at, u1_0.email, u1_0.name, u1_0.status from users u1_0 where u1_0.id = ?` | **4** |

`nPlusOneAlerts` reports the owner lookup with `count: 4`:

```json
{
  "sql": "select u1_0.id, u1_0.created_at, u1_0.email, u1_0.name, u1_0.status from users u1_0 where u1_0.id = ?",
  "count": 4
}
```

**Analysis:** one query loads all products, then one `users` lookup is issued per distinct owner (4 owners for 8 products). This is the classic **1 + N** pattern. Fixing it with `@EntityGraph(attributePaths = "owner")` or a `JOIN FETCH` query should bring `sqlCount` from 5 down to 1 and clear the N+1 alert.

### 3.3 Endpoints returning HTTP 500 — 0 SQL query

For all four failing endpoints, `sqlCount` is `0`: the request fails **before reaching the database**.

- **Root cause:** `java.lang.IllegalArgumentException: Name for argument ... not specified ... Ensure that the compiler uses the '-parameters' flag.`
- **Why:** the sample does not inherit `spring-boot-starter-parent` and its `maven-compiler-plugin` does not enable `<parameters>true</parameters>`, so `@RequestParam` / `@PathVariable` parameter names are unavailable via reflection.
- **Impact:** every parameterized endpoint (including `POST`, `PATCH`, `DELETE`) fails on invocation with the same error.

---

## 4. Example Prompts

```text
Trace GET /api/users with trace_endpoint_sql and list the normalized SQL queries with their execution counts.
```

```text
Trace GET /api/products/with-owners with trace_endpoint_sql and report sqlCount, distinctQueryCount and nPlusOneAlerts.
```

```text
Trace GET /api/products/expensive?minPrice=100 with trace_endpoint_sql and explain why sqlCount is 0.
```

```text
Use trace_endpoint_sql on GET /api/products/category?category=Electronics and inspect the responsePreview and log fields.
```

```text
Trace all GET endpoints under /api/ and summarize which ones execute SQL, which ones trigger N+1 alerts, and which ones return HTTP 500 before any SQL.
```

---

## 5. Summary

| Tool | Main parameters used | Key result | Status |
|---|---|---|---|
| `trace_endpoint_sql` | `method`, `path` | `/api/products/with-owners`: 5 SQL, 2 distinct queries, N+1 alert (`users where id = ?` × 4); `/api/users`: 1 SQL; 4 parameterized GET endpoints: HTTP 500, 0 SQL | ✅ Working |

### Caveats

- **Log dependency:** SQL extraction only sees SQL written to the target log file. If `SPRINGLENS_LOG_FILE` is missing/unreadable or SQL logging is disabled, `sqlCount` will be `0` even if the endpoint queried the database.
- **Parallel traffic:** external requests during the capture window can add unrelated log lines/SQL to the trace. The tool serializes its own log-window tools but cannot freeze application traffic.
- **HTTP 500 endpoints:** a 500 with `sqlCount = 0` does not prove the endpoint has no SQL; here the failure occurs in Spring MVC argument resolution before the service/repository layer is called.
- **N+1 threshold:** alerts only fire above 3 repetitions; queries executed 2–3 times are reported in `queries[]` but not flagged in `nPlusOneAlerts`.
