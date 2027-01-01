# SpringLens Testing Guide

Complete guide for testing the SpringLens Sample application with all 15 SpringLens MCP tools.

## Setup

1. **Start Sample App**:
   ```bash
   cd springlens-sample
   java -jar target/springlens-sample.jar
   ```

2. **Start SpringLens** (in another terminal):
   ```bash
   cd ../springlens
   java -jar target/springlens.jar
   ```

3. **Connect via MCP Client** (e.g., Claude Desktop, Cline, etc.)

---

## 15 SpringLens Tools - Test Scenarios

### Tool 1: `trace_endpoint_sql`
**Purpose**: Trace SQL queries executed during an HTTP request

**Test Case 1.1: Simple Query**
```
Endpoint: GET /api/users
Expected SQL:
  SELECT u1_0.id, u1_0.created_at, u1_0.email, u1_0.name, u1_0.status 
  FROM users u1_0
Expected Output: 4 user rows fetched
```

**Test Case 1.2: N+1 Detection**
```
Endpoint: GET /api/products/with-owners
Expected Queries: 5 SQL statements (1 + 4)
  1. SELECT p1_0.id, p1_0.category, p1_0.name, p1_0.owner_id, p1_0.price, p1_0.quantity, p1_0.sku 
     FROM products p1_0
  2-5. SELECT u1_0.id, u1_0.created_at, u1_0.email, u1_0.name, u1_0.status 
       FROM users u1_0 WHERE u1_0.id = ?
  (repeated 4 times, one per product)
Expected Alert: ⚠️ N+1 detected (5 queries, 1 + 4)
```

---

### Tool 2: `trace_endpoint_logs`
**Purpose**: Capture logs during an HTTP request

**Test Case 2.1: Trace Info Level**
```
Endpoint: GET /api/users
Expected Logs:
  [INFO] dev.springlens.sample.service.UserService: Fetching all users
  [DEBUG] dev.springlens.sample.service.UserService: SQL statement execution
Expected Output: 2-3 log lines
```

**Test Case 2.2: Trace Debug Level**
```
Endpoint: GET /api/products/expensive?minPrice=100
Expected Logs:
  [INFO] ProductService: Fetching expensive products (price >= 100.0)
  [DEBUG] Hibernate SQL statements
Expected Output: Detailed query logging
```

---

### Tool 3: `diagnose_endpoint`
**Purpose**: Comprehensive diagnosis combining SQL traces, logs, and root cause analysis

**Test Case 3.1: Endpoint Analysis**
```
Endpoint: GET /api/products/with-owners
Expected Output:
  - SQL Traces: 5 queries identified
  - Warnings: N+1 pattern detected
  - Root Cause: Lazy loading of owner entity
  - Recommendation: Use @Query with JOIN FETCH or add @BatchSize
```

**Test Case 3.2: Error Handling**
```
Endpoint: DELETE /api/users/999 (non-existent)
Expected Output:
  - SQL Traces: Query for user ID 999
  - Warnings: IllegalArgumentException "User not found"
  - Root Cause: No validation before delete attempt
```

---

### Tool 4: `inspect_db_schema`
**Purpose**: Inspect database schema, tables, indexes, and constraints

**Expected Output**:
```json
{
  "schema": "PUBLIC",
  "tables": [
    {
      "name": "users",
      "columns": [
        {"name": "id", "type": "BIGINT", "nullable": false, "key": "PRIMARY"},
        {"name": "email", "type": "VARCHAR", "nullable": false, "key": "UNIQUE"},
        {"name": "name", "type": "VARCHAR", "nullable": false},
        {"name": "status", "type": "VARCHAR", "nullable": false},
        {"name": "created_at", "type": "BIGINT", "nullable": false}
      ],
      "indexes": [
        {"name": "idx_email", "columns": ["email"], "unique": true},
        {"name": "idx_status", "columns": ["status"]}
      ]
    },
    {
      "name": "products",
      "columns": [...],
      "indexes": [
        {"name": "idx_sku", "columns": ["sku"], "unique": true},
        {"name": "idx_category", "columns": ["category"]},
        {"name": "idx_price", "columns": ["price"]}
      ],
      "foreignKeys": [
        {"column": "owner_id", "refTable": "users", "refColumn": "id"}
      ]
    }
  ]
}
```

---

### Tool 5: `inspect_db_stats`
**Purpose**: Inspect database statistics (table size, row count, index usage)

**Expected Output**:
```
users table:
  - Rows: 4
  - Indexes: 2 (idx_email, idx_status)
  - Index Usage: Both used

products table:
  - Rows: 8
  - Indexes: 3 (idx_sku, idx_category, idx_price)
  - Index Usage: idx_sku frequently used, idx_category moderate use
```

---

### Tool 6: `suggest_indexes`
**Purpose**: Analyze query patterns and suggest missing indexes

**Test Case 6.1: Run Expensive Query First**
```
GET /api/products/expensive?minPrice=100
  Query: SELECT p FROM products p WHERE p.price > 100
```

**Expected Output**:
```
Query Analysis:
  - Sequential Scan on products
  - Filter: price > 100
  - Suggestion: Create index on products(price) for frequent range queries
  - Current Indexes: idx_sku, idx_category, idx_price ✓ (already exists)
  - Status: No new indexes suggested (optimal)
```

---

### Tool 7: `inspect_actuator_metrics`
**Purpose**: Inspect Spring Boot Actuator metrics

**Expected Output**:
```
Metrics Available:
  - jvm.memory.used: 285 MB
  - jvm.memory.max: 512 MB
  - jvm.gc.live.data.size: 125 MB
  - jvm.threads.live: 15 threads
  - http.server.requests: 42 total (avg 145ms)
  - logback.events: 87 total logs
    - INFO: 42
    - DEBUG: 35
    - WARN: 10
    - ERROR: 0
```

---

### Tool 8: `inspect_threads`
**Purpose**: Inspect thread dump and detect deadlocks/locks

**Expected Output**:
```
Thread Summary:
  - Live Threads: 15
  - Peak Threads: 20
  - Daemon Threads: 12
  - Non-Daemon Threads: 3

Thread Details:
  1. "main" (RUNNABLE) - Main application thread
  2. "http-nio-8080-exec-1" to "http-nio-8080-exec-10" (WAITING) - HTTP workers
  3. "HikariPool-1-connection-adder" (WAITING) - Connection pool
  4. Various daemon threads (GC, JIT, etc.)

Locks: None detected
Deadlocks: None
```

---

### Tool 9: `inspect_loggers`
**Purpose**: Inspect logger configuration and levels

**Expected Output**:
```
Logger Configuration:
  Root Logger: WARN
  
  Configured Loggers:
    - dev.springlens.sample: INFO
    - org.hibernate.SQL: DEBUG
    - org.hibernate.type.descriptor.sql.BasicBinder: TRACE
    - org.springframework.boot: WARN
    - org.springframework.web: WARN

Effective Levels:
  - dev.springlens.sample: INFO
  - org.springframework: WARN
  - org.hibernate: DEBUG
```

---

### Tool 10: `debug_burst`
**Purpose**: Temporarily raise logger level, capture logs, then restore

**Test Case 10.1: Capture DEBUG Logs**
```
Target: dev.springlens.sample
Level: DEBUG (from current INFO)
Duration: 30 seconds

Run during this window:
  GET /api/users
  GET /api/products/search?sku=LT-001

Expected Captured Logs:
  [DEBUG] UserService: Fetching user by email...
  [DEBUG] ProductRepository: Executing query...
  [DEBUG] Hibernate column binding information

Restoration: After 30s, logger restored to INFO
```

---

### Tool 11: `inspect_db_activity`
**Purpose**: Inspect active database sessions and locks

**Expected Output** (PostgreSQL):
```
Active Sessions: 2
  - Session 1: idle
  - Session 2: active query (SELECT...)

Locks: None held
Blocking: None detected
```

**Expected Output** (H2):
```
Note: H2 in-memory database has minimal session/lock information.
Expected: Connection pool status (1/10 active connections)
```

---

### Tool 12: `inspect_top_queries`
**Purpose**: Inspect aggregated query statistics (PostgreSQL pg_stat_statements)

**Expected Output**:
```
Top Queries by Total Time:
  1. SELECT ... FROM products p WHERE p.price > ? (145ms, 2 calls)
  2. SELECT ... FROM users (78ms, 4 calls)
  3. SELECT ... FROM users u WHERE u.id = ? (312ms, 4 calls - N+1 penalty)

Top Queries by Call Count:
  1. SELECT ... FROM users u WHERE u.id = ? (4 calls)
  2. SELECT ... FROM products p WHERE p.price > ? (2 calls)
```

**Note**: Not available on H2; requires PostgreSQL with pg_stat_statements extension.

---

### Tool 13: `diagnose_setup`
**Purpose**: Verify SpringLens configuration and target app availability

**Expected Output**:
```
SpringLens Configuration:
  ✓ Target App: http://localhost:8080
  ✓ Actuator: http://localhost:8080/actuator
  ✓ Health: UP
  ✓ Version: Spring Boot 4.2.1
  ✓ Java: 17.0.9
  
Target Application Checks:
  ✓ Actuator Accessible
  ✓ Database Connected (H2 in-memory)
  ✓ Beans: 125 loaded
  ✓ Conditions: All matched

Warnings: None
```

---

### Tool 14: `inspect_context` (+ filters)
**Purpose**: Inspect Spring context (beans, conditions, env, mappings)

**Test Case 14.1: List Beans**
```
Filters: {"section": "BEANS", "limit": 10}
Expected Output:
  - sampleApplication (class: dev.springlens.sample.SampleApplication)
  - userController (class: dev.springlens.sample.controller.UserController)
  - productController (class: dev.springlens.sample.controller.ProductController)
  - userService (class: dev.springlens.sample.service.UserService)
  - productService (class: dev.springlens.sample.service.ProductService)
  - userRepository (class: JpaRepository Proxy)
  - productRepository (class: JpaRepository Proxy)
  ... (and 125 more beans)
```

**Test Case 14.2: Environment Variables**
```
Filters: {"section": "ENV", "filter": "spring.datasource"}
Expected Output:
  - spring.datasource.url: jdbc:h2:mem:testdb;MODE=PostgreSQL
  - spring.datasource.driver-class-name: org.h2.Driver
  - spring.datasource.username: sa
  - spring.datasource.password: [MASKED]
```

**Test Case 14.3: HTTP Mappings**
```
Filters: {"section": "MAPPINGS", "limit": 15}
Expected Output:
  GET /api/health → HealthController.health()
  GET /api/ready → HealthController.readiness()
  POST /api/users → UserController.createUser()
  GET /api/users → UserController.getAllUsers()
  GET /api/users/search → UserController.getUserByEmail()
  PATCH /api/users/{userId}/status → UserController.updateUserStatus()
  DELETE /api/users/{userId} → UserController.deleteUser()
  POST /api/products → ProductController.createProduct()
  GET /api/products/search → ProductController.getProductBySku()
  GET /api/products/category → ProductController.getProductsByCategory()
  GET /api/products/expensive → ProductController.getExpensiveProducts()
  GET /api/products/with-owners → ProductController.getProductsWithOwnerNames()
  PATCH /api/products/{productId}/price → ProductController.updateProductPrice()
  DELETE /api/products/{productId} → ProductController.deleteProduct()
  ... (and more Spring Boot auto-configured mappings)
```

---

### Tool 15: `explain_sql`
**Purpose**: Explain query execution plan (PostgreSQL EXPLAIN)

**Test Case 15.1: Simple Select**
```
SQL: SELECT * FROM users WHERE status = 'ACTIVE'
Expected Plan:
  Seq Scan on users
    Filter: status = 'ACTIVE'
    Rows: 2 (estimated 2, actual 2)
    Time: 0.234ms
  
Recommendation: Add index on status column
Current Index: idx_status ✓
Status: Efficient (index exists)
```

**Test Case 15.2: Join Query**
```
SQL: SELECT p.*, u.name FROM products p JOIN users u ON p.owner_id = u.id 
     WHERE p.price > 100
Expected Plan:
  Hash Join (products.owner_id = users.id)
    -> Seq Scan on products
         Filter: price > 100
         Rows: 4 (estimated 4)
    -> Hash (users)
         Rows: 4 (estimated 4)
  Time: 1.456ms
  
Recommendation: Efficient (join uses hash, no missing indexes)
```

---

## Test Execution Workflow

### Quick Test (5 minutes)
```bash
1. curl http://localhost:8080/api/health
2. SpringLens: trace_endpoint_sql → GET /api/users
3. SpringLens: inspect_db_schema
4. SpringLens: inspect_actuator_metrics
```

### Comprehensive Test (30 minutes)
```bash
1. Populate data: Run all GET endpoints
2. trace_endpoint_sql: GET /api/products/with-owners (N+1 detection)
3. trace_endpoint_logs: GET /api/products/expensive?minPrice=100
4. diagnose_endpoint: GET /api/products/with-owners (root cause analysis)
5. inspect_db_schema: Verify table structure
6. inspect_db_stats: Check table statistics
7. suggest_indexes: Analyze current indexes
8. inspect_actuator_metrics: Review performance metrics
9. inspect_threads: Verify thread pool health
10. inspect_loggers: Confirm logger configuration
11. debug_burst: Temporarily enable TRACE logging
12. inspect_context: Review beans, env, mappings
13. explain_sql: Analyze query execution plans
```

### Full Validation Suite
Run all steps above plus:
- Multiple endpoints to build comprehensive trace history
- Load testing (simulate high traffic)
- Stress testing (max load on N+1 endpoint)
- Clean shutdown and restart

---

## Expected Findings

### Performance Issues Detected
1. **N+1 Problem**: `/api/products/with-owners` endpoint
   - 5 SQL queries instead of 1
   - 4x slower than optimal
   - **Fix**: Use `@Query("SELECT p FROM Product p JOIN FETCH p.owner")`

### Index Recommendations
1. **Missing Indexes**: None (already optimized)
2. **Unused Indexes**: None (all indexes used)
3. **Optimization**: Already in place

### Logging Insights
1. **Log Level**: INFO for sample app (appropriate)
2. **Log Volume**: ~2-5 lines per request (optimal)
3. **Missing Logs**: None critical

### Resource Usage
1. **Memory**: ~300 MB (normal for Spring Boot)
2. **Threads**: 15 (healthy)
3. **GC Pauses**: < 50ms (acceptable)

---

## Success Criteria

✅ All 15 tools function without errors  
✅ N+1 problem detected on `/api/products/with-owners`  
✅ Schema inspection returns correct table/index structure  
✅ Actuator metrics accessible and meaningful  
✅ Thread analysis shows no deadlocks  
✅ Loggers correctly configured  
✅ No unexpected warnings or errors  

---

## Next Steps

1. Review findings in generated report
2. Implement recommended optimizations (if any)
3. Re-test with updated code
4. Integrate into CI/CD pipeline

For detailed setup instructions, see `SETUP.md`.
