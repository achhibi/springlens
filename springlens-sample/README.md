# SpringLens Sample Application

A minimal Spring Boot application designed for testing **SpringLens** MCP server.

## Quick Start

### Build
```bash
mvn clean package
```

### Run
```bash
mvn spring-boot:run
```

The application starts on `http://localhost:8080` with embedded H2 database.

### Access Points
- **Health Check**: `GET http://localhost:8080/api/health`
- **Actuator**: `http://localhost:8080/actuator`
- **H2 Console**: `http://localhost:8080/h2-console` (JDBC URL: `jdbc:h2:mem:testdb`)

---

## Features for SpringLens Testing

### 1. REST Endpoints
- **Users API** (`/api/users`): CRUD operations on users
- **Products API** (`/api/products`): CRUD operations on products
- **Health** (`/api/health`, `/api/ready`): Simple diagnostic endpoints

### 2. Database Schema
- **users** table: id, name, email, status, created_at
  - Indexes: `idx_email` (unique), `idx_status`
- **products** table: id, name, sku, category, price, quantity, owner_id
  - Indexes: `idx_sku` (unique), `idx_category`, `idx_price`
  - Foreign key: `owner_id` → users.id

### 3. N+1 Query Detection
- **Endpoint**: `GET /api/products/with-owners`
- **Demonstrates**: Intentional N+1 queries (one query per product to fetch owner)
- **Use with SpringLens**: `trace_endpoint_sql` detects repeated queries

### 4. Logging
- Structured logs at different levels (INFO, DEBUG, TRACE)
- Hibernate SQL logging enabled (see logs)
- Compatible with SpringLens log analysis

### 5. Metrics & Monitoring
- Spring Boot Actuator endpoints available
- Memory, threads, loggers, environment inspection ready

---

## Usage with SpringLens

### Step 1: Start Sample App
```bash
mvn spring-boot:run
```

### Step 2: Start SpringLens
```bash
java -jar ../springlens/target/springlens.jar
```

### Step 3: Call SpringLens Tools
See `examples/springlens-calls.sh` for concrete examples.

---

## Sample Data

The application initializes with sample data (see `src/main/resources/data.sql`):

| User ID | Name | Email | Status |
|---------|------|-------|--------|
| 1 | Alice Johnson | alice@example.com | ACTIVE |
| 2 | Bob Smith | bob@example.com | ACTIVE |
| 3 | Carol White | carol@example.com | SUSPENDED |
| 4 | David Brown | david@example.com | INACTIVE |

| Product ID | Name | Category | Price | Owner |
|------------|------|----------|-------|-------|
| 1 | Laptop Pro | Electronics | $1299.99 | Alice (ID 1) |
| 2 | Wireless Mouse | Electronics | $29.99 | Alice (ID 1) |
| 3 | USB-C Cable | Accessories | $12.99 | Bob (ID 2) |
| 4 | Monitor 4K | Electronics | $399.99 | Bob (ID 2) |
| 5 | Mechanical Keyboard | Electronics | $149.99 | Carol (ID 3) |
| 6 | Desk Lamp | Accessories | $49.99 | Carol (ID 3) |
| 7 | Phone Stand | Accessories | $19.99 | David (ID 4) |
| 8 | Battery Pack | Accessories | $59.99 | David (ID 4) |

---

## Endpoints Reference

### Health & Ready
```
GET /api/health           → Application status
GET /api/ready            → Readiness probe
```

### Users
```
POST   /api/users                    → Create user
GET    /api/users                    → List all users
GET    /api/users/search?email=...   → Find by email
PATCH  /api/users/{id}/status        → Update status
DELETE /api/users/{id}               → Delete user
```

### Products
```
POST   /api/products                           → Create product
GET    /api/products/search?sku=...            → Find by SKU
GET    /api/products/category?category=...    → Find by category
GET    /api/products/expensive?minPrice=...   → Find expensive products
GET    /api/products/with-owners              → **N+1 demo endpoint**
PATCH  /api/products/{id}/price                → Update price
DELETE /api/products/{id}                      → Delete product
```

---

## Testing with SpringLens

### Example 1: Basic Health Check
```bash
curl http://localhost:8080/api/health
# Then trace this endpoint with SpringLens
```

### Example 2: Trace SQL Queries
```bash
curl http://localhost:8080/api/users
# SpringLens → trace_endpoint_sql
# Shows SQL executed for GET /api/users
```

### Example 3: Detect N+1 Problem
```bash
curl http://localhost:8080/api/products/with-owners
# SpringLens → trace_endpoint_sql
# Detects N+1 (1 query for all products + 4 queries for owner names)
```

### Example 4: Inspect Schema
```bash
# SpringLens → inspect_db_schema
# Shows users and products tables with indexes and constraints
```

### Example 5: Check Actuator
```bash
curl http://localhost:8080/actuator/metrics
# SpringLens → inspect_actuator_metrics
# Shows application metrics, threads, loggers
```

---

## Configuration

### Database
- **Type**: H2 (in-memory, compatible with PostgreSQL mode)
- **Auto-create schema**: YES (ddl-auto=create-drop)
- **Sample data**: Loaded on startup from `data.sql`

### Logging
```yaml
logging:
  level:
    dev.springlens.sample: INFO
    org.hibernate.SQL: DEBUG
    org.hibernate.type.descriptor.sql.BasicBinder: TRACE
```

### Actuator
All endpoints exposed for testing:
```
/actuator/health
/actuator/metrics
/actuator/loggers
/actuator/threads
/actuator/env
```

---

## Architecture

```
src/main/java/dev/springlens/sample/
├── SampleApplication.java          # Entry point
├── controller/
│   ├── HealthController.java       # Health & readiness
│   ├── UserController.java         # User CRUD endpoints
│   ├── ProductController.java      # Product CRUD endpoints
├── service/
│   ├── UserService.java            # User business logic
│   ├── ProductService.java         # Product business logic (N+1 demo)
├── entity/
│   ├── User.java                   # User JPA entity
│   ├── Product.java                # Product JPA entity
└── repository/
    ├── UserRepository.java         # User data access
    └── ProductRepository.java      # Product data access
```

---

## Next Steps

1. **Start Sample App**: `mvn spring-boot:run`
2. **Start SpringLens**: `java -jar ../springlens/target/springlens.jar`
3. **Run Test Calls**: See `examples/springlens-calls.sh`
4. **Review Report**: Check generated `TEST_REPORT.md`

---

## License

This sample is part of the SpringLens project and is provided as-is for testing purposes.
