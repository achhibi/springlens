# SpringLens Sample Setup Guide

This guide explains how to set up and run the SpringLens Sample application alongside SpringLens.

## Prerequisites

- **Java 17+**: `java -version`
- **Maven 3.8+**: `mvn -version`
- **SpringLens JAR**: Built from `../springlens/target/springlens.jar`
- **Git**: For version control

## Step 1: Build Sample Application

```bash
cd springlens-sample
mvn clean package
```

This creates `target/springlens-sample.jar` (executable Spring Boot application).

## Step 2: Run Sample Application

```bash
java -jar target/springlens-sample.jar
```

Expected output:
```
  .   ____          _            __ _ _
 /\\ / ___'_ __ _ _(_)_ __  __ _ \ \ \ \
( ( )\___ | '_ | '_| | '_ \/ _` | \ \ \ \
 \\/  ___)| |_)| | | | | || (_| |  ) ) ) )
  '  |____| ./ |_| |_|_| |_|\__, | / / / /
 =========|_|==============|___/=/_/_/_/
 :: Spring Boot ::                (v4.2.1)

2025-01-01 10:00:00.000  INFO 12345 --- [main] d.s.sample.SampleApplication : Started SampleApplication in 3.456 seconds
```

Application is ready on `http://localhost:8080`.

### Verify Application is Running

```bash
curl http://localhost:8080/api/health
```

Expected response:
```json
{
  "status": "UP",
  "timestamp": 1704067200000,
  "application": "springlens-sample",
  "version": "1.0.0"
}
```

## Step 3: Access Actuator

Actuator endpoints are available on `http://localhost:8080/actuator`:

```bash
curl http://localhost:8080/actuator | grep "_links"
```

Available endpoints:
- `/actuator/health` — Application health
- `/actuator/metrics` — Metrics list
- `/actuator/loggers` — Logger configuration
- `/actuator/threads` — Thread dump
- `/actuator/env` — Environment variables
- `/actuator/beans` — Spring beans
- `/actuator/conditions` — Auto-configuration report

## Step 4: Run SpringLens

In a separate terminal:

```bash
cd ../springlens
java -jar target/springlens.jar
```

SpringLens starts as a local MCP server, listening on stdin/stdout.

### Test SpringLens is Ready

```bash
{
  printf '%s\n' '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"test","version":"0"}}}'
  printf '%s\n' '{"jsonrpc":"2.0","method":"notifications/initialized"}'
  printf '%s\n' '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
  sleep 5
} | java -jar target/springlens.jar 2>/tmp/springlens.log
```

Should output JSON-RPC responses with 15 tools.

## Step 5: Test Integration

Use the sample data to test SpringLens tools:

```bash
# Initialize sample data (already loaded in H2)
curl http://localhost:8080/api/users

# Trigger N+1 query scenario
curl http://localhost:8080/api/products/with-owners

# Other endpoints for analysis
curl http://localhost:8080/api/products/expensive?minPrice=100
curl http://localhost:8080/actuator/metrics
```

See `docs/SPRINGLENS-TESTING.md` for detailed SpringLens testing scenarios.

## Step 6: Generate Test Report

Run the test script:

```bash
bash examples/springlens-calls.sh > TEST_RESULTS.txt 2>&1
```

This exercises all endpoints and generates output for review.

---

## Architecture

### Sample App Port: 8080
```
Sample App (Port 8080)
├── Actuator (Port 8080)
├── User Endpoints (/api/users)
├── Product Endpoints (/api/products)
├── Health Endpoints (/api/health)
└── H2 Database (in-memory)
```

### SpringLens Configuration
SpringLens connects to Sample App via:
- **Base URL**: `http://localhost:8080`
- **Actuator URL**: `http://localhost:8080/actuator`
- **Database**: Not directly used (only via Sample App queries)

---

## Troubleshooting

### Port 8080 Already in Use
```bash
# Find process using port 8080
lsof -i :8080
# Kill it
kill -9 <PID>
```

### Application won't start
Check logs:
```bash
java -jar target/springlens-sample.jar 2>&1 | tail -50
```

### Actuator endpoints not accessible
Verify:
```bash
curl http://localhost:8080/actuator/health -v
```

### H2 Console Access
Visit `http://localhost:8080/h2-console`
- **JDBC URL**: `jdbc:h2:mem:testdb;MODE=PostgreSQL`
- **User**: `sa`
- **Password**: (empty)

---

## Next Steps

1. Review `docs/ENDPOINTS.md` for all available endpoints
2. Read `docs/SPRINGLENS-TESTING.md` for testing scenarios
3. Run `examples/springlens-calls.sh` for concrete examples
4. Integrate with SpringLens MCP tools

---

## FAQ

**Q: Can I use PostgreSQL instead of H2?**  
A: Yes. Update `application.yml`:
```yaml
spring.datasource.url: jdbc:postgresql://localhost:5432/springlens_sample
```

**Q: How do I add more sample data?**  
A: Edit `src/main/resources/data.sql` and rebuild.

**Q: Can I change the sample app port?**  
A: Yes. Update `application.yml`:
```yaml
server.port: 9090
```

**Q: Is the N+1 problem intentional?**  
A: Yes. The `/api/products/with-owners` endpoint deliberately triggers N+1 to demonstrate SpringLens detection.

---

For more details, see `README.md` and `docs/SPRINGLENS-TESTING.md`.
