# Contributing to SpringLens

Thank you for your interest in contributing to SpringLens! This document provides guidelines and instructions for contributing.

## Code of Conduct

- Be respectful and inclusive
- Provide constructive feedback
- Help others learn and grow

## Getting Started

### Prerequisites

- Java 17+
- Maven 3.8+
- Git
- IDE (IntelliJ IDEA, Eclipse, VS Code)

### Clone and Setup

```bash
git clone https://github.com/yourusername/springlens.git
cd opencode

# Build both projects
cd springlens && mvn clean install
cd ../springlens-sample && mvn clean install
```

### Verify Setup

```bash
cd springlens
mvn test
# Should pass all 415 tests
```

## Development Workflow

### 1. Create a Branch

```bash
git checkout -b feature/your-feature-name
# or
git checkout -b fix/your-bug-fix
```

### 2. Make Changes

- Follow the code style guidelines (see below)
- Write clear commit messages
- Add tests for new features
- Update documentation

### 3. Test Your Changes

```bash
cd springlens
mvn clean verify
# All tests and static analysis must pass
```

### 4. Commit

```bash
git add .
git commit -m "feat: Add your feature description"
# or
git commit -m "fix: Fix your bug description"
```

Use conventional commit format:
- `feat:` New feature
- `fix:` Bug fix
- `docs:` Documentation
- `test:` Tests
- `refactor:` Code refactoring
- `perf:` Performance improvement
- `chore:` Maintenance

### 5. Push and Create Pull Request

```bash
git push origin feature/your-feature-name
```

Then create a PR on GitHub with:
- Clear title
- Description of changes
- Related issues (if any)

## Code Style Guide

### Java

- **Version**: Java 17+
- **Formatting**: Spring style guide
- **Naming**: 
  - Classes: `PascalCase`
  - Methods: `camelCase`
  - Constants: `SCREAMING_SNAKE_CASE`
  - Private fields: `camelCase` with `private final`

### Complexity

- All methods must be < 50 lines
- Nesting depth ≤ 3 levels
- Use early returns for guards
- Break large methods into smaller ones

### Javadoc

All public classes and methods must have Javadoc:

```java
/**
 * Brief description of what this class/method does.
 * 
 * More detailed explanation if needed.
 * 
 * @param paramName Description of parameter
 * @return Description of return value
 * @throws SomeException When this exception is thrown
 */
public void myMethod(String paramName) throws SomeException {
    // Implementation
}
```

### Immutability

- Use `final` fields
- Use `record` for DTOs
- Avoid mutable shared state

### English Only

- All comments in English
- All Javadoc in English
- All variable names in English

## Testing Requirements

### Unit Tests

- 100% coverage required for new code
- Use JUnit Jupiter 5
- Use AssertJ for assertions
- Use Mockito for mocking
- Clear test names: `test<Method>_<Scenario>_<Expected>()`

Example:

```java
@Test
void testValidateSql_RejectsWrite_ThrowsException() {
    // Arrange
    String sql = "UPDATE users SET name = 'John' WHERE id = 1";
    
    // Act & Assert
    assertThatThrownBy(() -> validator.validate(sql))
        .isInstanceOf(SpringLensException.class)
        .hasFieldOrPropertyWithValue("code", ErrorCodes.INVALID_SQL);
}
```

### Integration Tests

- Use `@SpringBootTest` for boot tests
- Use mock HTTP servers for client tests
- Test both success and failure paths

## Security Considerations

### Never Break These Invariants

1. **stdout = JSON-RPC only** — No System.out, only SLF4J
2. **Local scope** — LocalhostGuard validates localhost only
3. **Secret masking** — Mask passwords, tokens, keys as `***MASKED***`
4. **Read-only SQL** — Only SELECT/WITH queries allowed
5. **Log restoration** — Log level must be restored after capture
6. **Before side effects** — Validate before any network/JDBC call
7. **No authentication bypass** — Respect Spring Security

### Security Review Checklist

- [ ] No SQL injection vulnerabilities
- [ ] No SSRF vulnerabilities
- [ ] Secrets are masked in output
- [ ] Input validation is comprehensive
- [ ] Timeouts are enforced
- [ ] Error messages don't leak sensitive info

## Documentation

### Update Documentation For

- New tools (add to `docs/TOOLS.md`)
- New parameters (update `springlens/CLAUDE.md`)
- New error codes (update `ErrorCodes.java` and docs)
- New features (update `README.md`)
- Examples (update `examples/prompts.md`)

### Documentation Format

- Use Markdown
- Include code examples
- Include expected output
- Link to related sections

## Performance Guidelines

- Avoid N+1 queries (use JOIN FETCH)
- Use prepared statements (never concatenate SQL)
- Enforce 30-second query timeouts
- Cache schema snapshots (30-second TTL)
- Batch database operations when possible

## Common Scenarios

### Adding a New MCP Tool

1. Create service class: `src/main/java/dev/springlens/service/YourService.java`
2. Create tool class: `src/main/java/dev/springlens/tools/YourTools.java`
3. Add annotations:
   ```java
   @Tool(name = "your_tool", description = "Description")
   public ToolResponse yourTool(@ToolParam(description = "...") String param) {
       // Implementation
   }
   ```
4. Add to `McpToolsConfig.java`
5. Add unit tests (100% coverage)
6. Update `docs/TOOLS.md`
7. Update `McpToolsConfigTest`
8. Run `mvn verify` — all tests must pass

### Fixing a Bug

1. Create a test that reproduces the bug
2. Fix the bug
3. Verify the test passes
4. Commit with message: `fix: Brief description`

### Refactoring

1. Ensure all tests pass before refactoring
2. Make changes incrementally
3. Run tests after each change
4. Commit with message: `refactor: Brief description`

## Pull Request Process

1. **Title**: Clear, concise title
2. **Description**: 
   - Why this change is needed
   - What was changed
   - How to test
3. **Tests**: All tests passing
4. **Documentation**: Updated if needed
5. **Review**: Address reviewer feedback

### PR Checklist

- [ ] Builds without warnings
- [ ] All tests passing (415+)
- [ ] Javadoc warnings: 0
- [ ] Static analysis passing (Checkstyle, SpotBugs)
- [ ] Documentation updated
- [ ] Conventional commit message
- [ ] No breaking changes

## Questions or Issues?

- **Bugs**: Open a GitHub Issue
- **Questions**: GitHub Discussions
- **Security Issues**: Email security@springlens.dev (private)

## Resources

- [Spring Framework Docs](https://spring.io/projects/spring-framework)
- [Spring Boot Docs](https://spring.io/projects/spring-boot)
- [MCP Specification](https://spec.modelcontextprotocol.io/)
- [Java 17 Features](https://www.oracle.com/java/technologies/javase/17-relnotes.html)

## License

By contributing, you agree that your contributions will be licensed under the same MIT License.

---

Thank you for contributing to SpringLens! 🚀
