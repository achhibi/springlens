# Phase 3 — Exhaustive Quality Review: 8 Lots × 76 Classes

This document defines the exact scope and checklist for Phase 3, executed lot by lot using the java-quality-review skill.

## Lot 1: Root & Config (8 classes)

**Files**:
1. `src/main/java/dev/springlens/SpringLensApplication.java` — Spring Boot entry point
2. `src/main/java/dev/springlens/SpringLensException.java` — Exception with code/message/hint
3. `src/main/java/dev/springlens/ErrorCodes.java` — Stable error code catalog
4. `src/main/java/dev/springlens/config/SpringLensProperties.java` — Configuration binding
5. `src/main/java/dev/springlens/config/StartupSecurityValidator.java` — Boot validation (fixed in Phase 1)
6. `src/main/java/dev/springlens/config/HttpClientConfig.java` — RestClient + HttpClient (updated in Phase 2B)
7. `src/main/java/dev/springlens/config/JsonConfig.java` — Jackson 3 config (updated in Phase 2C)
8. `src/main/java/dev/springlens/config/McpToolsConfig.java` — MCP tool registration

**Quality Grid Focus**:
- [ ] SRP: each class has single responsibility, no god classes
- [ ] Complexity: all methods < 50 lines, nesting ≤ 3
- [ ] Jackson 3 idioms: NON_NULL on JsonConfig, no manual null handling in serialization
- [ ] English Javadoc: all public + protected fully documented
- [ ] Constructor validation: `Objects.requireNonNull(...)` on all parameters
- [ ] No wildcard imports, all explicit
- [ ] No System.out, no printStackTrace()

**After Fixing**: `mvn test` must pass.

---

## Lot 2: Security (4 classes)

**Files**:
1. `src/main/java/dev/springlens/security/LocalhostGuard.java` — Localhost + IPv6 validation (updated in Phase 2A)
2. `src/main/java/dev/springlens/security/ReadOnlySqlValidator.java` — SQL dialect-aware validation (updated in Phase 2A)
3. `src/main/java/dev/springlens/security/SecretMasker.java` — ***MASKED*** masking (updated in Phase 2A)
4. `src/main/java/dev/springlens/security/SqlLexer.java` — SQL tokenization (updated in Phase 2A)

**Quality Grid Focus**:
- [ ] SRP: each class does one thing (guard, validate, mask, lex)
- [ ] Complexity: LocalhostGuard.validate, SqlLexer.tokenize may be complex → extract sub-methods
- [ ] No duplicate regex patterns; use `private static final Pattern` precompiled
- [ ] Javadoc: security constraints clearly documented
- [ ] No mutable state; all fields final and defensive
- [ ] Comprehensive tests (Phase 2A may have fixed failing tests)

**After Fixing**: `mvn test` including fixed LocalhostGuardTest.

---

## Lot 3: HTTP Client (7 classes)

**Files**:
1. `src/main/java/dev/springlens/client/TargetHttpClient.java` — prepare() + execute()
2. `src/main/java/dev/springlens/client/ActuatorClient.java` — GET /actuator + logger endpoints
3. `src/main/java/dev/springlens/client/HeadersParser.java` — headersJson parsing/validation
4. `src/main/java/dev/springlens/client/HttpCallResult.java` — response wrapper (migrate to record)
5. `src/main/java/dev/springlens/client/ResponsePreviewReader.java` — truncated response preview
6. `src/main/java/dev/springlens/client/LoggerLevels.java` — logger level model (migrate to record)
7. `src/main/java/dev/springlens/client/TransportErrors.java` — HTTP error mapping

**Quality Grid Focus**:
- [ ] SRP: ActuatorClient may have deep nesting → extract sub-methods
- [ ] HeadersParser.parse: complex validation → extract sub-methods for each rule
- [ ] Migrate HttpCallResult + LoggerLevels to immutable `record`
- [ ] Centralise HttpCallResult serialization (used by 4 services) → shared `JsonNodes` utility
- [ ] ResponsePreviewReader: truncate logic → use centralized `StringUtils.truncate(...)`
- [ ] No mutable ObjectNode; all outputs immutable
- [ ] Javadoc: HTTP semantics (no redirects, headers masked, etc.) clearly explained

**After Fixing**: `mvn test` including ResponsePreviewReaderTest, etc.

---

## Lot 4: Schema & Dialect (7 classes)

**Files** (DatabaseDialect classes created in Phase 1):
1. `src/main/java/dev/springlens/service/dialect/DatabaseDialect.java` — Interface (created Phase 1)
2. `src/main/java/dev/springlens/service/dialect/PostgresDialect.java` — PostgreSQL (created Phase 1)
3. `src/main/java/dev/springlens/service/dialect/MySQLDialect.java` — MySQL (created Phase 1)
4. `src/main/java/dev/springlens/service/dialect/MariaDBDialect.java` — MariaDB (created Phase 1)
5. `src/main/java/dev/springlens/service/dialect/OracleDialect.java` — Oracle (created Phase 1)
6. `src/main/java/dev/springlens/service/schema/SchemaSnapshot.java` — Immutable schema model
7. `src/main/java/dev/springlens/service/schema/SchemaSnapshotLoader.java` — JDBC schema reading
8. `src/main/java/dev/springlens/service/schema/SchemaRenderer.java` — JSON output + warnings

**Quality Grid Focus** (Phase 1 created new classes; Phase 3 refines):
- [ ] DatabaseDialect: all methods small and focused; no god classes
- [ ] Dialects: each has dedicated dangerous function lists, URL patterns, EXPLAIN strategies
- [ ] SchemaSnapshot: all fields final (immutable record if possible)
- [ ] SchemaSnapshotLoader: split complex load() → loadTables(), loadIndexes(), loadForeignKeys(), loadViews()
- [ ] SchemaRenderer: output DTO records; no ObjectNode mutation
- [ ] Javadoc: SQL syntax, dialect-specific rules documented
- [ ] ForeignKeyWarnings, IndexSuggestions: use centralized warning/error builders

**After Fixing**: `mvn test` including SchemaSnapshotLoaderTest, etc.

---

## Lot 5: Context & Actuator (8 classes)

**Files**:
1. `src/main/java/dev/springlens/service/context/ContextInspectionService.java` — Facade (updated Phase 2C)
2. `src/main/java/dev/springlens/service/context/ActuatorPayload.java` — Defensive JSON reading
3. `src/main/java/dev/springlens/service/context/ContextSection.java` — Enum BEANS/CONDITIONS/etc.
4. `src/main/java/dev/springlens/service/context/BeansProjector.java` — Bean filtering/sorting
5. `src/main/java/dev/springlens/service/context/ConditionsProjector.java` — Condition filtering
6. `src/main/java/dev/springlens/service/context/EnvProjector.java` — ENV filtering + masking
7. `src/main/java/dev/springlens/service/context/FlywayProjector.java` — Flyway migration extraction
8. `src/main/java/dev/springlens/service/context/MappingsProjector.java` — MVC mapping extraction

**Quality Grid Focus**:
- [ ] ContextInspectionService: validate args → call projectors → mask → return DTO (simple, < 50 lines)
- [ ] Projectors: each focuses on one section; extract sorting/filtering into small methods
- [ ] ActuatorPayload: defensive reads using centralized `JsonNodes.getOrDefault(...)`, etc.
- [ ] No `.deepCopy()` (immutable approach); only on mutation-unsafe ObjectNode if needed
- [ ] Output: migrate to record DTOs; no ObjectNode mutation
- [ ] Javadoc: Actuator endpoint paths, filtering logic, masking rules documented

**After Fixing**: `mvn test` including ContextInspectionServiceTest, ProjectorTests.

---

## Lot 6A: Database Services (10 classes)

**Files**:
1. `src/main/java/dev/springlens/service/ReadOnlyJdbcExecutor.java` — JDBC prepared statement wrapper (updated Phase 2B)
2. `src/main/java/dev/springlens/service/DbActivityService.java` — pg_stat_activity
3. `src/main/java/dev/springlens/service/DbSchemaAnalyzer.java` — Index analysis, FK support
4. `src/main/java/dev/springlens/service/DbSchemaService.java` — Facade: schema + stats
5. `src/main/java/dev/springlens/service/DbStatsService.java` — pg_stat_user_tables/indexes
6. `src/main/java/dev/springlens/service/ExplainPlanSynthesizer.java` — EXPLAIN parsing + synthesis
7. `src/main/java/dev/springlens/service/IndexSuggestionService.java` — N+1 detection, index proposals
8. `src/main/java/dev/springlens/service/SqlExplainService.java` — EXPLAIN (ANALYZE, BUFFERS) JSON
9. `src/main/java/dev/springlens/service/TopQueriesService.java` — pg_stat_statements aggregation
10. `src/main/java/dev/springlens/service/SqlNormalizer.java` — SQL normalization (? literals)

**Quality Grid Focus**:
- [ ] ReadOnlyJdbcExecutor: all methods small; PreparedStatement parameterization clear
- [ ] Services: each reads ONE view/function; extract parsing/filtering into sub-methods
- [ ] ExplainPlanSynthesizer: complex tree walk → extract traversal, cost calc, warning detection
- [ ] SqlNormalizer: use centralized regex `private static final Pattern`
- [ ] TopQueriesService: SQL aggregation without mutation; use `LinkedHashMap` or record DTOs
- [ ] No N+1 SQL; batch reads where possible (Phase 2B may have optimized)
- [ ] Javadoc: SQL queries, result models, limits (MAX_NODES, MAX_SEQ_SCANS, etc.) documented

**After Fixing**: `mvn test` including all DB service tests.

---

## Lot 6B: HTTP/Log/Coordination (16 classes)

**Files**:
1. `src/main/java/dev/springlens/service/ActuatorMetricsService.java` — /actuator/metrics
2. `src/main/java/dev/springlens/service/BurstDebugService.java` — Temporary log level + restore
3. `src/main/java/dev/springlens/service/EndpointDiagnosisService.java` — diagnose_endpoint
4. `src/main/java/dev/springlens/service/EndpointLogTraceService.java` — trace_endpoint_logs
5. `src/main/java/dev/springlens/service/EndpointTraceService.java` — trace_endpoint_sql
6. `src/main/java/dev/springlens/service/LogLineParser.java` — Structured log parsing (updated Phase 2B)
7. `src/main/java/dev/springlens/service/LogTailService.java` — Log file tail + rotate detection (updated Phase 2B)
8. `src/main/java/dev/springlens/service/LogWindowCapture.java` — Log snapshot/delta read
9. `src/main/java/dev/springlens/service/LoggersInspectionService.java` — inspect_loggers
10. `src/main/java/dev/springlens/service/NPlusOneDetector.java` — N+1 aggregation
11. `src/main/java/dev/springlens/service/SetupDiagnosisService.java` — diagnose_setup (updated Phase 2A)
12. `src/main/java/dev/springlens/service/SqlLogParser.java` — Multi-format SQL extraction (updated Phase 2B)
13. `src/main/java/dev/springlens/service/ThreadDumpAnalyzer.java` — Lock cycle detection
14. `src/main/java/dev/springlens/service/ThreadDumpService.java` — inspect_threads
15. `src/main/java/dev/springlens/service/ToolArguments.java` — Shared bounds/filters/masking
16. `src/main/java/dev/springlens/service/TraceCoordinator.java` — Exclusive log lock (updated Phase 2B)

**Quality Grid Focus**:
- [ ] LogLineParser, SqlLogParser: complex regexes → centralize in `private static final Pattern`; extract parsing methods
- [ ] Shared ANSI regex for both → `StringUtils.stripAnsi(...)`
- [ ] LogTailService: UTF-8 safe truncation → centralized `StringUtils.truncateSafeUTF8(...)`
- [ ] TraceCoordinator: lock semantics clear; extract wait/release logic
- [ ] BurstDebugService: CRITICAL — `restoreArmed = true` only after successful read, restoration in `finally`; extract validation, restoration into sub-methods
- [ ] EndpointDiagnosisService, EndpointLogTraceService: validate args before snapshot; extract log reading/analysis
- [ ] ToolArguments: bounds as `public static final int`; no magic numbers in services
- [ ] Javadoc: Thread safety, invariants (e.g., restoration guarantees), timeouts all documented

**After Fixing**: `mvn test` including all log/trace tests. Fix LogTailServiceTest rotation failure.

---

## Lot 7: MCP Tool Classes (16 classes)

**Files**:
1. `src/main/java/dev/springlens/tools/ToolResults.java` — Tool call wrapper, serialization
2. `src/main/java/dev/springlens/tools/ContextTools.java` — Context inspection tool
3. `src/main/java/dev/springlens/tools/TraceTools.java` — Endpoint trace tools
4. `src/main/java/dev/springlens/tools/ExplainTools.java` — EXPLAIN tools
5. `src/main/java/dev/springlens/tools/SchemaTools.java` — Schema inspection tools
6. `src/main/java/dev/springlens/tools/BurstDebugTools.java` — Burst debug tool
7. `src/main/java/dev/springlens/tools/EndpointLogTools.java` — Endpoint log tools
8. `src/main/java/dev/springlens/tools/EndpointDiagnosisTools.java` — Endpoint diagnosis tools
9. `src/main/java/dev/springlens/tools/ActuatorMetricsTools.java` — Actuator metrics tools
10. `src/main/java/dev/springlens/tools/ThreadsTools.java` — Thread dump tools
11. `src/main/java/dev/springlens/tools/LoggersTools.java` — Logger inspection tools
12. `src/main/java/dev/springlens/tools/SetupTools.java` — Setup diagnosis tools
13. `src/main/java/dev/springlens/tools/DbActivityTools.java` — DB activity tools
14. `src/main/java/dev/springlens/tools/DbStatsTools.java` — DB stats tools
15. `src/main/java/dev/springlens/tools/TopQueriesTools.java` — Top queries tools
16. `src/main/java/dev/springlens/tools/IndexSuggestionTools.java` — Index suggestion tools

**Quality Grid Focus**:
- [ ] Tool descriptions: multi-SGBD aware ("works on PostgreSQL, MySQL, MariaDB, Oracle")
- [ ] ToolResults: compact, no mutations; straightforward wrapping
- [ ] Each `*Tools` class: delegates to service, error handling consistent
- [ ] `@Tool` + `@ToolParam` descriptions: comprehensive, English, consistent
- [ ] Javadoc: public + protected methods fully documented
- [ ] No duplicate tool registration in McpToolsConfig
- [ ] Return types: always ObjectNode or record DTOs, never mutable lists

**After Fixing**: `mvn test` including all tool tests. Gate: `mvn javadoc:javadoc` green (no warnings).

---

## Lot 8: Test Classes (33+ classes)

**Files**: All `src/test/java/**/*Test.java` + `*IT.java`

**Quality Grid Focus**:
- [ ] Test naming: `test<What>_<Expected>Outcome()` format
- [ ] Fixtures: reusable mocks, builders; no copy-paste setup
- [ ] Assertions: AssertJ fluent (`.isEqualTo(...)`, `.contains(...)`, not JUnit)
- [ ] Arrange-Act-Assert structure: clear separation
- [ ] Mocks: Mockito inline maker, auto-attach; verify interactions explicitly
- [ ] No hardcoded values; use constants or builders
- [ ] Test coverage: all public methods + edge cases (null, empty, large, negative values)

**After Fixing**: `mvn test` + coverage report.

---

## Per-Lot Execution Workflow

For each lot:

1. **Apply quality-review skill** to all classes in the lot
2. **Fix issues**:
   - Reduce complexity (methods > 50 lines, nesting > 3)
   - Factorize duplication
   - Update Javadoc
   - Fix naming
   - Add tests if missing
3. **Verify**: `mvn test` — ensure all tests pass
4. **Report**:
   ```markdown
   ### Lot N: [Name]
   
   #### Classes Reviewed (N total)
   - ClassName.java: [issue1, issue2, ...] → ✅ FIXED / ⚠️ WARNINGS / ❌ FAILED
   - ...
   
   #### Summary
   - Issues found: N
   - Issues fixed: N
   - Tests passing: N/N
   - Javadoc warnings: 0
   
   #### Status
   ✅ PASSED (all classes compliant with grid)
   ```

5. **Gate**: `mvn test` + `mvn javadoc:javadoc` green
6. **Next Lot**: Repeat

---

## Final Gate (After All 8 Lots)

```bash
mvn clean test
mvn javadoc:javadoc
mvn verify  # Static analysis (Checkstyle, SpotBugs, JaCoCo)
```

**Expected**: 100% of 76 classes audited, 349+ tests passing, 0 Javadoc warnings, static analysis gates met.

---

## Success Definition

After Phase 3 completion:
✅ 76/76 main classes reviewed  
✅ All classes conform to java-quality-review grid  
✅ 349+ tests pass  
✅ 0 Javadoc warnings  
✅ Complexity reduced (all methods < 50 lines, nesting ≤ 3)  
✅ Zero duplication (shared utilities in place)  
✅ Java 21 idioms applied (records, final fields, Objects.requireNonNull, etc.)  
✅ Jackson 3 patterns applied (NON_NULL, record DTOs, JsonNodes utility)  
✅ 100% English documentation  
✅ All security invariants maintained  
