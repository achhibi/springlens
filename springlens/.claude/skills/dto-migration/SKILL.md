---
name: dto-migration
description: Safe procedure for migrating manual Jackson ObjectNode/ArrayNode JSON construction to immutable Java 21 record DTOs with Jackson 3 while preserving 100% of existing MCP JSON contracts.
---

# Skill: Migrate `ObjectNode` to Immutable Record DTOs (Jackson 3)

## Rules
1. **Jackson 3 only**: use `tools.jackson.databind.*` and `com.fasterxml.jackson.annotation.*` (only if required and compatible with Spring Boot 4.2 / Jackson 3 — check Maven classpath first).
2. **Preserve exact JSON contract**:
   - Before editing a service, inspect its existing unit tests and `docs/TOOLS.md` to list every JSON key, nesting level, null vs omitted behavior, and field type.
   - If a field MUST serialize as explicit `null` (e.g. `originalConfiguredLevel: null` or `httpStatus: null`), annotate or model it explicitly so `NON_NULL` does not silently drop it.
   - If a field MUST be omitted when `null` (previously written with `putIfNotNull`), let `JsonInclude.Include.NON_NULL` handle it automatically.
3. **Immutable Java 21 records**:
   - Use compact constructors (`List.copyOf(...)` / `Map.copyOf(...)`) where defensive immutability matters.
   - Keep `ToolResults.run(jsonMapper, ...)` as the single serialization boundary (it already accepts `Supplier<Object>`).
   - If existing tests assert on `ObjectNode` returned directly by a service method, either keep a thin adapter or update tests cleanly while verifying byte-for-byte JSON equivalence via `jsonMapper.valueToTree(...)`.
4. **Do NOT convert Actuator inputs**:
   - Keep `ActuatorPayload` on `JsonNode` for reading `/actuator/*` responses because Actuator payloads vary across Spring Boot versions.
5. **Verification**:
   - Run the affected service tests + `McpToolsConfigTest` + `mvn javadoc:javadoc` after each migrated service.
