---
name: verify-springlens
description: Runs the full SpringLens verification gate (compile, unit tests, doclint Javadoc, stdout invariant check, static analysis, and STDIO JSON-RPC smoke test). Use before finishing any task or PR.
---

# Skill: Verify SpringLens

Execute every step in order and stop immediately if a check fails so the root cause can be fixed.

## Step 1 — Enforce Invariant #1 (`stdout` = JSON-RPC only)
Run:
```bash
! grep -rnE '\bSystem\.out\b|\.printStackTrace\s*\(' src/main/java
```
Expected: no matches (exit code 0).

## Step 2 — Compile & Run Unit Tests
Run:
```bash
mvn test
```
Expected: all unit tests pass (0 failures, 0 errors).

## Step 3 — Verify Public Javadoc (`doclint=all`)
Run:
```bash
mvn javadoc:javadoc
```
Expected: `BUILD SUCCESS` with zero warnings or errors.

## Step 4 — Static Analysis & Coverage (if configured in `pom.xml`)
Run:
```bash
mvn verify
```
Expected: Spotless/Checkstyle, SpotBugs, and JaCoCo thresholds pass.

## Step 5 — Package & STDIO JSON-RPC Smoke Test
Build the executable JAR and verify that `stdout` emits **only** valid JSON-RPC lines (logs go to `stderr`):
```bash
mvn -q -DskipTests package
{
  printf '%s
' '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"smoke","version":"0"}}}'
  printf '%s
' '{"jsonrpc":"2.0","method":"notifications/initialized"}'
  printf '%s
' '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
  sleep 10
} | java -jar target/springlens.jar 2>/tmp/springlens-stderr.log > /tmp/springlens-stdout.log
```
Verify:
1. Every non-empty line in `/tmp/springlens-stdout.log` is valid JSON (`jsonrpc: "2.0"`).
2. Response `id: 2` lists all 15 SpringLens MCP tools.
3. No uncaught exceptions or circular dependency errors in `/tmp/springlens-stderr.log`.

## Output Format
Report a concise summary table: Check | Status | Details (test count, warnings, tool count).
