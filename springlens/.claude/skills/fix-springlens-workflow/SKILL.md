---
name: fix-springlens-workflow
description: Orchestrates the 5 specialized SpringLens agents in the optimal sequential + parallel workflow to fix startup/security/dialect bugs, eliminate java.sql.Statement, modernize JSON mapping, and add CI/integration tests.
---

# Skill: SpringLens Remediation Workflow

Coordinate the 5 agents in `.claude/agents/` in strict dependency order so parallel work never collides on the same files.

## Phase 0 — Proof of Bugs (QA Baseline)
- Invoke **`qa-verifier`** to add `SpringLensContextBootTest` (proving the `StartupSecurityValidator` circular dependency and skipped URL validation) and run `mvn javadoc:javadoc` to record baseline failures.

## Phase 1 — Foundations (Sequential)
- Invoke **`architect-dialect`** to:
  1. Fix `StartupSecurityValidator` (remove circular dependency, wire `@Bean DatabaseDialect` via `DatabaseDialectResolver`, enforce fail-fast startup validation).
  2. Define the enriched `DatabaseDialect` SPI.
  3. Update `pom.xml` (optional DB drivers, Spotless/Checkstyle, SpotBugs, JaCoCo, Failsafe + `-Pit` Testcontainers profile).
- Gate: `mvn test-compile` passes.

## Phase 2 — Parallel Hardening (Run in Parallel — Disjoint Files)
Launch these 3 agents concurrently:
1. **`security-auditor`**: `LocalhostGuard` (`allowNonLocalhost` for JDBC, `[::1]`, DBMS URL rules), dialect-aware `SqlLexer` & `ReadOnlySqlValidator` (`/*!...*/`, backticks, Oracle `q'[...]'`, dangerous functions), `SecretMasker` (JWT/API keys), `SqlLexer` Javadoc fix.
2. **`jdbc-performance`**: `HttpClientConfig` timeouts + `Redirect.NEVER`, `ReadOnlyJdbcExecutor` safe rollback + connection timeouts, `TraceCoordinator` bounded `tryLock`, `LogTailService` bug fixes, `Statement` -> `PreparedStatement` + `Connection.isValid(5)` + `SchemaSnapshot` TTL cache.
3. **`json-craftsmanship`**: `JsonConfig` (`NON_NULL`), unified `JsonNodes` helper, remove redundant `deepCopy()`, migrate service outputs to immutable `record` DTOs, fix `BurstDebugService` Javadoc, standardize English comments.

## Phase 3 — Multi-DBMS Integration (Sequential)
- Invoke **`architect-dialect`** + **`jdbc-performance`** to:
  1. Finalize and bug-fix `PostgresDialect`, `MySqlDialect` (+ MariaDB), `OracleDialect`.
  2. Wire `@Bean DatabaseDialect` into all 7 DB services and remove duplicated PostgreSQL SQL constants.
  3. Implement multi-dialect `EXPLAIN` parsing in `ExplainPlanSynthesizer`.
  4. Update `@Tool` descriptions, `application.yml`, and `CLAUDE.md`.

## Phase 4 — Verification & CI (Sequential)
- Invoke **`qa-verifier`** to:
  1. Add all unit tests and `-Pit` Testcontainers integration tests.
  2. Create `.github/workflows/ci.yml`.
  3. Execute the `verify-springlens` skill (including STDIO JSON-RPC smoke test) and produce the final report.
