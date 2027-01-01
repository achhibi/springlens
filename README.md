# SpringLensMCP: MCP Server for Application Analysis & Diagnostics

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17+-green.svg)](https://www.oracle.com/java/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.1-green.svg)](https://spring.io/projects/spring-boot)
[![Maven](https://img.shields.io/badge/Maven-3.8+-blue.svg)](https://maven.apache.org/)
[![Tests](https://img.shields.io/badge/tests-415%2F415-brightgreen.svg)](springlens/pom.xml)
[![Code Quality](https://img.shields.io/badge/quality-100%25-brightgreen.svg)](#code-quality)

> **SpringLens** is a production-ready MCP (Model Context Protocol) server that provides comprehensive analysis and diagnostics for Spring Boot applications via HTTP. Inspect SQL queries, trace logs, analyze performance, suggest optimizations, and diagnose issues—all through a powerful set of 15 diagnostic tools.

---

## 🎯 Overview

### What is SpringLensMCP?

SpringLensMCP is an **MCP server** that connects to your Spring Boot application and provides deep insights through:

- 🔍 **SQL Query Analysis**: Trace executed queries, detect N+1 patterns, explain query plans
- 📊 **Performance Metrics**: Inspect memory, threads, garbage collection, request latencies
- 🐛 **Log Analysis**: Capture logs, trace root causes, identify errors and warnings
- 🗄️ **Database Inspection**: Schema analysis, index recommendations, table statistics
- ⚙️ **Configuration Review**: Inspect beans, environment variables, auto-configuration status
- 🔐 **Security Hardened**: Read-only SQL, secret masking, localhost validation

### Architecture

```
┌─────────────────────────────────────────────────┐
│   MCP Client (Claude Desktop, Cline, etc.)      │
└────────────────────┬────────────────────────────┘
                     │ JSON-RPC
                     ▼
┌─────────────────────────────────────────────────┐
│   SpringLensMCP MCP Server (STDIO)                  │
│   • 15 Diagnostic Tools                          │
│   • Multi-SGBD Support (PostgreSQL, MySQL, etc.) │
│   • Security Hardened                            │
└────────────────────┬────────────────────────────┘
                     │ HTTP/JDBC
                     ▼
┌─────────────────────────────────────────────────┐
│   Your Spring Boot Application                   │
│   • Actuator Endpoints                           │
│   • Database (PostgreSQL, MySQL, etc.)           │
│   • Logs and Metrics                             │
└─────────────────────────────────────────────────┘
```

---

## 📁 Repository Structure

This is a **monorepo** containing two projects:

```
springlens/  (monorepo)
│
├── springlens/                      # ⭐ MCP Server (core)
│   ├── README.md                    # 📖 MCP Server documentation
│   ├── src/main/java/dev/springlens/
│   │   ├── config/                  # Spring configuration
│   │   ├── security/                # Security (LocalhostGuard, SecretMasker, etc.)
│   │   ├── client/                  # HTTP & Actuator clients
│   │   ├── service/                 # Business logic (15 tools)
│   │   ├── tools/                   # MCP tool definitions
│   │   ├── service/dialect/         # Multi-SGBD support (PostgreSQL, MySQL, etc.)
│   │   └── service/schema/          # Database schema analysis
│   ├── src/test/java/               # 415 unit tests
│   ├── docs/
│   │   ├── ARCHITECTURE.md          # System design & components
│   │   ├── TOOLS.md                 # All 15 tools contract & examples
│   │   └── SECURITY.md              # Security model & threats
│   ├── target/springlens.jar        # Executable (40 MB)
│   ├── CLAUDE.md                    # Developer reference (for contributors)
│   └── pom.xml
│
├── springlens-sample/               # ⭐ Reference Test Application
│   ├── README.md                    # 📖 Sample application documentation
│   ├── src/main/java/dev/springlens/sample/
│   │   ├── controller/              # REST endpoints
│   │   ├── service/                 # Business logic
│   │   ├── entity/                  # JPA entities
│   │   └── repository/              # Data access
│   ├── src/main/resources/
│   │   ├── application.yml          # Configuration
│   │   └── data.sql                 # Sample data
│   ├── docs/                        # Testing scenarios & endpoint docs
│   ├── examples/                    # Test scripts
│   ├── target/springlens-sample.jar # Executable (56 MB)
│   └── pom.xml
│
├── .github/workflows/
│   ├── ci.yml                       # CI/CD: Compile, Test, Verify
│   └── release.yml                  # Release automation (on git tags)
│
├── docs/                            # (Repository-level docs)
│   └── [future: deployment guide, architecture diagrams]
│
├── README.md                        # 📖 This file (project overview & quick start)
├── CONTRIBUTING.md                  # 📖 How to contribute
├── RELEASE.md                       # 📖 Release process & versioning
├── SAMPLE_INTEGRATION_SUMMARY.md    # 📖 Integration guide (MCP ↔ Sample)
├── LICENSE                          # MIT License
├── .gitignore                       # Git ignore patterns
└── .git/                            # Git repository
```

---

## 📚 Documentation

### Project Documentation
- **[springlens/README.md](springlens/README.md)** — Complete MCP Server documentation (prerequisites, setup, tools, security)
- **[springlens-sample/README.md](springlens-sample/README.md)** — Sample Spring Boot application (endpoints, setup, testing)
- **[SAMPLE_INTEGRATION_SUMMARY.md](SAMPLE_INTEGRATION_SUMMARY.md)** — Integration guide between SpringLensMCP and Sample App

### Architecture & Design
- **[docs/ARCHITECTURE.md](springlens/docs/ARCHITECTURE.md)** — System design, components, data flow
- **[docs/TOOLS.md](springlens/docs/TOOLS.md)** — Contract of all 15 diagnostic tools
- **[docs/SECURITY.md](springlens/docs/SECURITY.md)** — Security model, threats, safeguards

### Development
- **[CONTRIBUTING.md](CONTRIBUTING.md)** — How to contribute (setup, workflow, guidelines)
- **[RELEASE.md](RELEASE.md)** — Release process and automation
- **[springlens/CLAUDE.md](springlens/CLAUDE.md)** — Developer reference (invariants, conventions, pitfalls)

### Getting Started
1. Start with **[README.md](README.md)** (this file) for overview
2. Read **[springlens/README.md](springlens/README.md)** for detailed MCP Server setup
3. Try the **[springlens-sample/README.md](springlens-sample/README.md)** for testing
4. See **[docs/TOOLS.md](springlens/docs/TOOLS.md)** for tool examples

---

## 🚀 Quick Start

### Prerequisites

- **Java 17+** (tested with Java 17.0.9)
- **Maven 3.8+**
- **Git**
- **Spring Boot 4.2.1** application (or use the included sample)

### 1. Clone Repository

```bash
git clone https://github.com/yourusername/springlens.git
cd springlens
```

### 2. Build SpringLens MCP Server

```bash
cd springlens
mvn clean package
# Creates: target/springlens.jar (40 MB)
```

### 3. Start SpringLens

```bash
java -jar target/springlens.jar
# Starts as MCP server (STDIO-based)
```

### 4. Connect via MCP Client

Use Claude Desktop, Cline, or any MCP-compatible client to connect SpringLens.

**Example Claude Desktop Config** (`claude_desktop_config.json`):
```json
{
  "mcpServers": {
    "springlens": {
      "command": "java",
      "args": ["-jar", "/path/to/springlens.jar"]
    }
  }
}
```

### 5. Test with Sample Application (Optional)

```bash
cd ../springlens-sample
mvn clean package
java -jar target/springlens-sample.jar
# Runs on http://localhost:8080

# In another terminal, start SpringLens:
cd ../springlens
java -jar target/springlens.jar
```

See `springlens-sample/docs/SPRINGLENS-TESTING.md` for 15 complete test scenarios.

---

## 15 Diagnostic Tools

### Core Tools

| # | Tool | Purpose | Example |
|---|------|---------|---------|
| 1 | `trace_endpoint_sql` | Trace SQL queries | "GET /api/users" → 1 SELECT query |
| 2 | `trace_endpoint_logs` | Capture application logs | Logs during HTTP request |
| 3 | `diagnose_endpoint` | Root cause analysis | N+1 detected → recommendation |
| 4 | `inspect_db_schema` | Database structure | Tables, columns, indexes |
| 5 | `inspect_db_stats` | Table statistics | Row counts, index usage |
| 6 | `suggest_indexes` | Index recommendations | Missing indexes for queries |
| 7 | `explain_sql` | Query execution plans | EXPLAIN ANALYZE output |
| 8 | `inspect_actuator_metrics` | Performance metrics | Memory, threads, requests/sec |
| 9 | `inspect_threads` | Thread analysis | Thread state, locks, deadlocks |
| 10 | `inspect_loggers` | Logger configuration | Log levels, handlers |
| 11 | `debug_burst` | Capture debug logs | Temporarily raise log level |
| 12 | `inspect_db_activity` | Active sessions | Running queries, locks |
| 13 | `inspect_top_queries` | Query statistics | Slowest queries (PostgreSQL) |
| 14 | `diagnose_setup` | Configuration validation | Connectivity, availability |
| 15 | `inspect_context` | Spring context | Beans, environment, mappings |

---

## Features

### 🔐 Security-First Design

- **Read-only SQL**: All queries are validated and read-only
- **Secret Masking**: Passwords, tokens, API keys are masked as `***MASKED***`
- **LocalhostGuard**: Restricts connections to localhost (configurable)
- **No Authentication Bypass**: Respects Spring Security, never follows redirects

### 🌍 Multi-SGBD Support

Supported databases:
- PostgreSQL (primary, fully featured)
- MySQL 8+ (supported)
- MariaDB (supported)
- Oracle (supported via thin URLs)

### 📊 Production-Ready

- **415 unit tests** (100% passing)
- **Zero javadoc warnings** (doclint=all)
- **100% code audit** (76 classes reviewed)
- **GitHub Actions CI/CD** included
- **All 7 invariants verified**

### ⚡ Performance Optimized

- **PreparedStatement** everywhere (no SQL injection)
- **30-second query timeout** (configurable)
- **Schema cache TTL** (30 seconds)
- **Log window** (configurable burst capture)

---

## Configuration

### SpringLens Properties

```yaml
springlens:
  # Target Spring Boot application
  target-base-url: http://localhost:8080
  actuator-base-url: http://localhost:8080/actuator
  
  # Database connection (JDBC URL)
  db-url: jdbc:postgresql://localhost:5432/myapp
  db-username: postgres
  db-password: secret
  
  # Security
  allow-non-localhost: false  # Only set to 'true' if you know what you're doing
  
  # Database dialect (auto-detected from URL scheme)
  database: postgresql  # postgresql, mysql, mariadb, oracle
```

### Environment Variables

```bash
SPRINGLENS_TARGET_BASE_URL=http://localhost:8080
SPRINGLENS_ACTUATOR_BASE_URL=http://localhost:8080/actuator
SPRINGLENS_DB_URL=jdbc:postgresql://localhost:5432/myapp
SPRINGLENS_ALLOW_NON_LOCALHOST=false  # CAUTION: Only for trusted networks
```

---

## 📦 Using GitHub Packages

### Option 1: Download Pre-built JAR

Download the latest JAR from **[Releases](https://github.com/achhibi/springlens/releases)**:

```bash
# Download v0.2.0
wget https://github.com/achhibi/springlens/releases/download/v0.2.0/springlens.jar

# Run directly
java -jar springlens.jar
```

### Option 2: Use Maven Packages (GitHub Packages)

Configure your `~/.m2/settings.xml`:

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0
          http://maven.apache.org/xsd/settings-1.0.0.xsd">

  <activeProfiles>
    <activeProfile>github</activeProfile>
  </activeProfiles>

  <profiles>
    <profile>
      <id>github</id>
      <repositories>
        <repository>
          <id>central</id>
          <url>https://repo1.maven.org/maven2</url>
        </repository>
        <repository>
          <id>github</id>
          <url>https://maven.pkg.github.com/achhibi/springlens</url>
          <snapshots>
            <enabled>true</enabled>
          </snapshots>
        </repository>
      </repositories>
    </profile>
  </profiles>

  <servers>
    <server>
      <id>github</id>
      <username>USERNAME</username>
      <password>TOKEN</password>
    </server>
  </servers>
</settings>
```

Replace:
- `USERNAME` with your GitHub username
- `TOKEN` with a GitHub Personal Access Token (with `read:packages` scope)

Then add to your `pom.xml`:

```xml
<dependency>
  <groupId>dev.springlens</groupId>
  <artifactId>springlens</artifactId>
  <version>0.2.0</version>
</dependency>
```

### Option 3: Use Gradle

Add to your `build.gradle`:

```gradle
repositories {
  maven {
    url = uri("https://maven.pkg.github.com/achhibi/springlens")
    credentials {
      username = System.getenv("GITHUB_ACTOR")
      password = System.getenv("GITHUB_TOKEN")
    }
  }
}

dependencies {
  implementation 'dev.springlens:springlens:0.2.0'
}
```

---

## Testing

### Run Unit Tests

```bash
cd springlens
mvn test
# 415/415 tests passing ✅
```

### Run Javadoc Verification

```bash
cd springlens
mvn javadoc:javadoc
# 0 warnings ✅
```

### Run Complete Verification

```bash
cd springlens
mvn verify
# Checkstyle, SpotBugs, JaCoCo ✅
```

### Run Sample Application Tests

```bash
cd springlens-sample
mvn clean package
java -jar target/springlens-sample.jar &
sleep 5

# Test endpoints
curl http://localhost:8080/api/health
curl http://localhost:8080/api/users
curl http://localhost:8080/api/products/with-owners  # N+1 demo

# See docs/SPRINGLENS-TESTING.md for 15 complete scenarios
```

---

## Documentation

### SpringLens Core

- **[CLAUDE.md](springlens/CLAUDE.md)** — Developer guide, architecture, commands
- **[docs/ARCHITECTURE.md](springlens/docs/ARCHITECTURE.md)** — Component architecture
- **[docs/TOOLS.md](springlens/docs/TOOLS.md)** — 15 tools specification
- **[docs/SECURITY.md](springlens/docs/SECURITY.md)** — Security analysis and safeguards

### Sample Application

- **[springlens-sample/README.md](springlens-sample/README.md)** — Quick start
- **[springlens-sample/docs/SETUP.md](springlens-sample/docs/SETUP.md)** — Detailed setup
- **[springlens-sample/docs/ENDPOINTS.md](springlens-sample/docs/ENDPOINTS.md)** — REST API reference (14 endpoints)
- **[springlens-sample/docs/SPRINGLENS-TESTING.md](springlens-sample/docs/SPRINGLENS-TESTING.md)** — 15 test scenarios

### Integration

- **[SAMPLE_INTEGRATION_SUMMARY.md](SAMPLE_INTEGRATION_SUMMARY.md)** — Integration guide

---

## Code Quality

### Metrics

| Metric | Value |
|--------|-------|
| **Tests** | 415/415 passing |
| **Pass Rate** | 100% |
| **Main Classes** | 76/76 audited |
| **Javadoc Warnings** | 0 |
| **Code Complexity** | All methods < 50 lines |
| **Duplication** | Zero |
| **Security Issues** | None |

### Static Analysis

```bash
cd springlens
mvn verify
# Checkstyle, SpotBugs, JaCoCo all passing
```

### Compliance

- ✅ SRP (Single Responsibility Principle)
- ✅ Java 21 idioms (records, final fields, sealed classes)
- ✅ Jackson 3 patterns (immutable records, JsonNodes utility)
- ✅ 100% English documentation
- ✅ All 7 non-negotiable invariants

---

## Architecture Highlights

### Multi-SGBD Support

```
DatabaseDialect (interface)
├── PostgresDialect
├── MySqlDialect
├── MariaDbDialect
└── OracleDialect

All tools use DatabaseDialect for:
- SQL dialect-specific features
- Timeout configurations
- Explain command formats
- Dangerous function detection
```

### Security Layers

```
Request → StartupSecurityValidator → LocalhostGuard 
       → TargetHttpClient.prepare → SecretMasker 
       → ReadOnlySqlValidator → ReadOnlyJdbcExecutor (setReadOnly + rollback)
```

### Service Architecture

```
15 Tools → ToolResults → Service Layer → Client (HTTP/JDBC)
         └→ Serializes to JSON-RPC
```

---

## Contributing

### Code Style

- **Java 17+** required
- **SRP**: Each class has single responsibility
- **Complexity**: All methods < 50 lines
- **Naming**: Clear, explicit identifiers
- **Testing**: 100% test coverage required
- **Documentation**: All public methods documented (English)

### Adding a New Tool

1. Create service in `src/main/java/dev/springlens/service/`
2. Create tool class in `src/main/java/dev/springlens/tools/`
3. Add `@Tool` and `@ToolParam` annotations
4. Add unit tests (100% coverage)
5. Update `docs/TOOLS.md`
6. Update `McpToolsConfigTest`
7. Run `mvn verify` and ensure all tests pass

---

## Deployment

### Docker (Optional)

```dockerfile
FROM openjdk:17-slim
WORKDIR /app
COPY springlens/target/springlens.jar .
EXPOSE 9000  # if using HTTP adapter
ENTRYPOINT ["java", "-jar", "springlens.jar"]
```

### Kubernetes (Optional)

```yaml
apiVersion: v1
kind: Pod
metadata:
  name: springlens
spec:
  containers:
  - name: springlens
    image: springlens:latest
    ports:
    - containerPort: 9000
```

### Local Development

```bash
# Build
cd springlens
mvn clean package

# Run
java -jar target/springlens.jar

# Connect via Claude Desktop
# Update claude_desktop_config.json with path to JAR
```

---

## Troubleshooting

### "Connection refused" on localhost

- Ensure your Spring Boot app is running on port 8080
- Check `SPRINGLENS_TARGET_BASE_URL` is correct
- Verify Actuator is enabled: `/actuator/health` returns 200

### "Non-localhost blocked" error

- SpringLens only connects to localhost by default (security)
- To connect to remote, set `SPRINGLENS_ALLOW_NON_LOCALHOST=true`
- ⚠️ Only do this on trusted networks

### "No tool methods found" warning

- This is expected at startup (Spring AI auto-configuration noise)
- Verify tools are loaded: Check `/api/tools/list` response
- 15 tools should be listed

### Slow N+1 detection

- Log level SQL queries for diagnosis
- Rebuild indexes: `mvn install` on sample app
- See `springlens-sample/docs/SPRINGLENS-TESTING.md`

---

## License

[MIT License](LICENSE) — See LICENSE file for details

---

## Citation

If you use SpringLens in your research or project, please cite:

```bibtex
@software{springlens2027,
  title={SpringLens: MCP Server for Spring Boot Application Analysis},
  author={Your Name},
  year={2027},
  url={https://github.com/yourusername/springlens}
}
```

---

## Support & Feedback

- 📖 **Documentation**: See `docs/` directories
- 🐛 **Issues**: GitHub Issues
- 💬 **Discussions**: GitHub Discussions
- 📧 **Email**: your-email@example.com

---

## Roadmap

### v1.1 (Planned)
- [ ] PostgreSQL pg_stat_statements dashboard
- [ ] MySQL slow query log integration
- [ ] Real-time metric streaming
- [ ] Custom metric definitions

### v2.0 (Planned)
- [ ] Web UI dashboard
- [ ] Time-series metric storage (InfluxDB)
- [ ] Alert definitions and notifications
- [ ] Integration with monitoring systems (Prometheus, Grafana)

---

## Acknowledgments

- Built with **Spring Boot 4.2.1**
- Uses **Spring AI MCP Server 2.1.1**
- Testing with **JUnit Jupiter 6** + **Mockito** + **AssertJ**
- Inspired by production database diagnostic tools

---

**License**: MIT

---

*Last Updated: 2027-01-01*
