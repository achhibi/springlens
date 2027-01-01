---
name: java-quality-review
description: Exhaustive code quality audit grid applied to every Java class. Ensures SRP, Java 21 idioms, Jackson 3 patterns, English Javadoc, and zero duplication.
---

# Skill: Java Quality Review

## Audit Grid for Every Class

Apply these checks **systematically** to each Java file. Update the checklist as you verify each point.

### 1. **SRP & Complexity**
- [ ] No method exceeds 50 lines; use guard clauses and extract cohesive sub-methods
- [ ] Nesting depth ≤ 3 levels (use early returns for guards)
- [ ] Single responsibility per class; no god classes (>300 LOC)
- [ ] Cohesion: all fields used by multiple methods; no unused fields
- [ ] Constructor: all parameters assigned or `Objects.requireNonNull(...)`

### 2. **Zero Duplication**
- [ ] No copy-paste code; factorize similar patterns:
  - `HttpCallResult` serialization (used by 4 services) → centralized helper
  - ANSI regex `ANSI` pattern (LogLineParser, SqlLogParser) → `private static final Pattern`
  - `truncate(...)` logic (3+ classes) → `StringUtils.truncate(...)`
  - `putNullableText(...)` on ObjectNode → `JsonNodes.putNullableText(...)`
  - All `JsonNode` defensive reads → centralized `JsonNodes` utility (cast, default, option)
- [ ] No wildcard imports (`.*`); all imports explicit
- [ ] No duplicate constants; use `public static final` shared in a common class

### 3. **Java 21 & Defensive Programming**
- [ ] No raw types (`List` → `List<T>`)
- [ ] All public method parameters are non-null: `Objects.requireNonNull(param, "param")` or `@NonNull` annotation
- [ ] Service classes: all constructor parameters final and validated
- [ ] Immutable data: use `record` for DTOs (via dto-migration skill), not mutable POJO
- [ ] Use `Pattern.compile(...)` in `private static final` for regex; never dynamic `.replaceAll(regex, ...)`
- [ ] `try-with-resources` for all I/O, `Connection`, `Statement`, `ResultSet`
- [ ] Proper null handling: use `Optional` for nullable returns, not `null` checks sprinkled everywhere
- [ ] No `catch (Exception e)` or bare `catch (...)` swallowing errors; catch specific types

### 4. **Jackson 3 & JSON Output**
- [ ] `JsonConfig.java` sets `NON_NULL` mapper feature (excludes null fields)
- [ ] Output classes: prefer immutable `record` DTO over `ObjectNode` mutation
- [ ] `ActuatorPayload` & `ContextInspectionService` defensively read input JSON (use `JsonNode` with fallback defaults)
- [ ] No `.deepCopy()` on outputs (Jackson 3 `JsonNode` is immutable; only on mutation-unsafe ObjectNode)
- [ ] Tool outputs serialized by `ToolResults.run(...)` to compact JSON

### 5. **Javadoc & English**
- [ ] 100% English: class-level Javadoc, all public methods, all public fields
- [ ] `@param`, `@return`, `@throws` for public methods
- [ ] No blank Javadoc; each line explains purpose, not syntax
- [ ] Comments explain *why* (invariant, order dependency, security reason), not *what*
- [ ] Commit: `mvn javadoc:javadoc` must pass with zero warnings/errors (`doclint=all`)

### 6. **Security & Invariants (from CLAUDE.md)**
- [ ] `LocalhostGuard.validate(...)` called before any network/JDBC call
- [ ] `ReadOnlySqlValidator.validate(...)` called on all user SQL before execution
- [ ] `SecretMasker.maskNode(...)` applied to all sensitive JSON **before** filtering
- [ ] `ReadOnlyJdbcExecutor`: `setReadOnly(true)` + `setAutoCommit(false)` + `rollback()` in `finally`
- [ ] `BurstDebugService`: `restoreArmed = true` only after successful read, restoration in `finally`
- [ ] No `System.out`, no `printStackTrace()`; use SLF4J only
- [ ] No authentication bypass, no redirects, only GET/HEAD/OPTIONS/POST

### 7. **Naming & Clarity**
- [ ] Variable names are explicit, not cryptic (`result` → `executionResult`, `e` → `exception`)
- [ ] Method names match their purpose: `validate()`, `extract()`, `normalize()`, not `process()` or `handle()`
- [ ] Constant names are `SCREAMING_SNAKE_CASE`
- [ ] No abbreviations unless widespread (e.g., `sql`, `db`, `http` OK; `tgt`, `exc` not)

### 8. **Testing & Verification**
- [ ] Every public method has at least one unit test
- [ ] Mocks and fixtures are reusable, not duplicated across test classes
- [ ] Test names clearly state the expected outcome: `testValidateSql_RejectsWrite()` not `testSql()`
- [ ] AssertJ fluent assertions: `.isEqualTo(...)`, `.contains(...)`, not JUnit `assertEquals()`

### 9. **Performance & Reliability**
- [ ] No N+1 SQL queries; batch or aggregate when possible
- [ ] Connection/Statement/ResultSet closed in `finally` or try-with-resources
- [ ] Timeouts set: HTTP 3s connect / 30s read, JDBC 30s query
- [ ] Logging: correct level (DEBUG for trace data, WARN for errors, no INFO spam)
- [ ] Caching: TTL on repeated lookups (e.g., `SchemaSnapshot` 30s)

### 10. **Static Analysis**
- [ ] No SpotBugs warnings (null pointer, resource leak, race condition)
- [ ] No Checkstyle violations (line length, formatting, naming)
- [ ] No Spotless formatting diffs

---

## Reporting Template

For each class, document:

```markdown
### ClassName
- **File**: `src/.../ClassName.java` (LOC)
- **Issues Found**: 
  - [Issue 1 & Fix] (category: SRP/Duplication/Java21/Jackson/Javadoc/Security/Naming/Testing)
  - [Issue 2 & Fix]
  - ...
- **Status**: ✅ PASSED / ⚠️ WARNINGS (n) / ❌ FAILED (n)
- **Test Result**: `mvn -q test` green after fixes
```

---

## Execution Order

Apply in **8 lots** (see main orchestration plan):
1. Root & config (8 classes)
2. Security (4 classes)
3. HTTP Client (7 classes)
4. Schema & Dialect (7 classes)
5. Context & Actuator (8 classes)
6A. Database Services (10 classes)
6B. HTTP/Log Services (16 classes)
7. Tool Classes (16 classes)
8. Test Classes (33+ classes)

After each lot, run `mvn test` and report a summary table.
