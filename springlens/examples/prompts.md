# Example Prompts for SpringLens

15 ready-to-copy prompts in Claude Desktop or Claude Code, one per MCP tool.

## 1. `inspect_spring_context` — Understanding the Spring Context

```
Inspects my application's auto-configuration conditions (conditions section) and explains why
FlywayAutoConfiguration does not apply, with the exact message.
```

```
Show me the beans whose name contains "order" and their dependencies, then list the HTTP mappings that expose /api/orders.
```

## 2. `trace_endpoint_sql` — Detecting N+1 on an Endpoint

```
Trace a GET /api/orders?page=0&size=20 with trace_endpoint_sql and tell me if a SQL query is executed
more than 3 times. Give the exact number of executions and the normalized query concerned.
```

## 3. `explain_sql_query` — Analyzing a Slow Query

```
Explain the query SELECT * FROM orders WHERE status = 'ACTIVE' ORDER BY created_at DESC with
analyze=true, then summarize the estimated cost, real time, rows read and Seq Scans to fix.
```

## 4. `inspect_db_schema` — Checking Schema and Indexes

```
Inspect the orders schema (tableFilter="order") and list foreign keys without a supporting index (MISSING_FK_INDEX),
with the corresponding index creation SQL command.
```

## 5. `debug_burst` — Seeing Detailed Logs of a Call

```
Temporarily set com.example.OrderService to DEBUG, call GET /api/orders/42, show me the captured log lines,
then confirm that the original logger level has been properly restored.
```

## 6. `trace_endpoint_logs` — Seeing New Logs from a Call

```
Call GET /api/orders/42 with trace_endpoint_logs (levelFilter="ERROR", loggerFilter="OrderService")
and list the new log entries, their levels and messages.
```

## 7. `diagnose_endpoint` — Diagnosing an HTTP Query

```
Diagnose GET /api/orders/42 with diagnose_endpoint and summarize the detected SQL, N+1 alerts and
WARN/ERROR events with their root causes.
```

## 8. `inspect_actuator_metrics` — Inspecting an Actuator Metric

```
List the Actuator metric names, then detail http.server.requests with tag method=GET.
```

## 9. `inspect_threads` — Inspecting a Thread Dump

```
Inspect a thread dump with inspect_threads (onlyBlocked=true) and explain blocked threads
and potential deadlock cycles.
```

## 10. `inspect_loggers` — Seeing Logger Levels

```
List Actuator loggers with their configured and effective level, keeping only explicitly configured loggers
(onlyConfigured=true).
```

## 11. `diagnose_setup` — Diagnosing SpringLens Configuration

```
Run diagnose_setup and summarize OK, WARN and FAIL checks, including availability of pg_stat_statements
and the log file.
```

## 12. `inspect_db_activity` — Seeing PostgreSQL Activity

```
Inspect PostgreSQL activity with inspect_db_activity (minDurationMs=1000) and summarize active sessions,
ongoing transactions and blocking edges.
```

## 13. `inspect_db_stats` — Seeing Database Statistics

```
Inspect per-table and per-index statistics with inspect_db_stats (includeUnusedIndexes=true) and list
never-used indexes (idx_scan=0).
```

## 14. `inspect_top_queries` — Seeing the Most Expensive Queries

```
List the most expensive queries with inspect_top_queries (orderBy="totalTime", limit=10) and
summarize aggregated queries by normalized query.
```

## 15. `suggest_indexes` — Suggesting Indicative Indexes

```
Suggest indexes for SELECT * FROM orders WHERE status = 'PAID' AND id > 5 with suggest_indexes
(sql, analyze=false) and summarize the suggestions, without executing DDL.
```

Other ready-to-use prompts are available in [`README.md`](README.md).

---

## 15 MCP Tools — Quick Reference

| Tool | Parameters | Key Feature |
|---|---|---|
| `inspect_spring_context` | `section`, `filter` | Context projection from Actuator |
| `trace_endpoint_sql` | `method`, `path`, `headersJson`, `body` | HTTP call + SQL delta tracing |
| `explain_sql_query` | `sql`, `analyze` | PostgreSQL EXPLAIN ANALYZE |
| `inspect_db_schema` | `tableFilter` | Schema inspection with FK warnings |
| `debug_burst` | `loggerName`, `level`, `method`, `path`, `headersJson` | Temporary logger level change |
| `trace_endpoint_logs` | `method`, `path`, `headersJson`, `body`, `levelFilter`, `loggerFilter` | Log file delta tracing |
| `diagnose_endpoint` | `method`, `path`, `headersJson`, `body`, `includeSql`, `includeLogs` | Endpoint diagnosis |
| `inspect_actuator_metrics` | `metric`, `tagsJson` | Actuator metrics inspection |
| `inspect_threads` | `threadFilter`, `onlyBlocked`, `maxStackFrames` | Thread dump inspection |
| `inspect_loggers` | `filter`, `onlyConfigured` | Logger level inspection |
| `diagnose_setup` | (no parameters) | SpringLens configuration diagnosis |
| `inspect_db_activity` | `minDurationMs`, `includeIdleInTransaction`, `maxRows` | PostgreSQL activity inspection |
| `inspect_db_stats` | `tableFilter`, `includeUnusedIndexes` | Database statistics inspection |
| `inspect_top_queries` | `orderBy`, `minCalls`, `limit` | Top expensive queries |
| `suggest_indexes` | `sql`, `analyze` | Index suggestions |