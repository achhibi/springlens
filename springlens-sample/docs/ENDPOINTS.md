# SpringLens Sample - REST API Endpoints

Complete reference for all REST endpoints in the springlens-sample application.

---

## Health & Diagnostics

### GET /api/health
**Purpose**: Health check endpoint

**Response**:
```json
{
  "status": "UP",
  "timestamp": 1704067200000,
  "application": "springlens-sample",
  "version": "1.0.0"
}
```

**HTTP Status**: 200 OK

**Use with SpringLens**: 
- `trace_endpoint_sql`: Verify endpoint reachability
- `diagnose_endpoint`: Confirm basic operation

---

### GET /api/ready
**Purpose**: Readiness probe for orchestration systems (Kubernetes, etc.)

**Response**:
```json
{
  "ready": "true",
  "database": "connected"
}
```

**HTTP Status**: 200 OK

---

## User Management

### POST /api/users
**Purpose**: Create a new user

**Parameters**:
- `name` (required, string): User full name
- `email` (required, string): Email address (unique)
- `status` (optional, string, default="ACTIVE"): ACTIVE, INACTIVE, SUSPENDED

**Example**:
```bash
curl -X POST "http://localhost:8080/api/users?name=John%20Doe&email=john@example.com&status=ACTIVE"
```

**Response** (201):
```json
{
  "id": 5,
  "name": "John Doe",
  "email": "john@example.com",
  "status": "ACTIVE",
  "createdAt": 1704240000000
}
```

**Use with SpringLens**: 
- `trace_endpoint_sql`: Track INSERT statement

---

### GET /api/users
**Purpose**: List all users

**Parameters**: None

**Example**:
```bash
curl http://localhost:8080/api/users
```

**Response** (200):
```json
[
  {
    "id": 1,
    "name": "Alice Johnson",
    "email": "alice@example.com",
    "status": "ACTIVE",
    "createdAt": 1704067200000
  },
  {
    "id": 2,
    "name": "Bob Smith",
    "email": "bob@example.com",
    "status": "ACTIVE",
    "createdAt": 1704153600000
  },
  {
    "id": 3,
    "name": "Carol White",
    "email": "carol@example.com",
    "status": "SUSPENDED",
    "createdAt": 1704240000000
  },
  {
    "id": 4,
    "name": "David Brown",
    "email": "david@example.com",
    "status": "INACTIVE",
    "createdAt": 1704326400000
  }
]
```

**Use with SpringLens**:
- `trace_endpoint_sql`: Track SELECT statement (1 query)
- `trace_endpoint_logs`: Capture service logs
- `inspect_actuator_metrics`: Measure HTTP latency
- `inspect_threads`: Observe thread utilization

---

### GET /api/users/search
**Purpose**: Search user by email

**Parameters**:
- `email` (required, string): Email address to search

**Example**:
```bash
curl "http://localhost:8080/api/users/search?email=alice@example.com"
```

**Response** (200):
```json
{
  "id": 1,
  "name": "Alice Johnson",
  "email": "alice@example.com",
  "status": "ACTIVE",
  "createdAt": 1704067200000
}
```

**Response when not found** (200):
```json
null
```

**Use with SpringLens**:
- `trace_endpoint_sql`: Track indexed query (uses idx_email)
- `suggest_indexes`: Verify index efficiency

---

### PATCH /api/users/{userId}/status
**Purpose**: Update user status

**Parameters**:
- `userId` (path): User ID
- `status` (query): New status (ACTIVE, INACTIVE, SUSPENDED)

**Example**:
```bash
curl -X PATCH "http://localhost:8080/api/users/3/status?status=ACTIVE"
```

**Response** (200):
```json
{
  "id": 3,
  "name": "Carol White",
  "email": "carol@example.com",
  "status": "ACTIVE",
  "createdAt": 1704240000000
}
```

**HTTP Status**: 200 OK

**Use with SpringLens**:
- `trace_endpoint_sql`: Track UPDATE statement

---

### DELETE /api/users/{userId}
**Purpose**: Delete a user

**Parameters**:
- `userId` (path): User ID

**Example**:
```bash
curl -X DELETE http://localhost:8080/api/users/5
```

**Response**: No content

**HTTP Status**: 204 No Content

**Use with SpringLens**:
- `trace_endpoint_sql`: Track DELETE statement

---

## Product Management

### POST /api/products
**Purpose**: Create a new product

**Parameters**:
- `name` (required, string): Product name
- `sku` (required, string): Stock Keeping Unit (unique)
- `category` (required, string): Product category
- `price` (required, number): Unit price
- `quantity` (required, integer): Stock quantity
- `ownerId` (required, integer): Owner user ID

**Example**:
```bash
curl -X POST "http://localhost:8080/api/products?name=External%20SSD&sku=SSD-001&category=Storage&price=149.99&quantity=20&ownerId=1"
```

**Response** (201):
```json
{
  "id": 9,
  "name": "External SSD",
  "sku": "SSD-001",
  "category": "Storage",
  "price": 149.99,
  "quantity": 20,
  "owner": {
    "id": 1,
    "name": "Alice Johnson",
    "email": "alice@example.com",
    "status": "ACTIVE",
    "createdAt": 1704067200000
  }
}
```

**Use with SpringLens**:
- `trace_endpoint_sql`: Track INSERT + FK validation
- `inspect_db_schema`: Verify foreign key constraint

---

### GET /api/products/search
**Purpose**: Search product by SKU

**Parameters**:
- `sku` (required, string): Stock Keeping Unit

**Example**:
```bash
curl "http://localhost:8080/api/products/search?sku=LT-001"
```

**Response** (200):
```json
{
  "id": 1,
  "name": "Laptop Pro",
  "sku": "LT-001",
  "category": "Electronics",
  "price": 1299.99,
  "quantity": 5,
  "owner": {
    "id": 1,
    "name": "Alice Johnson",
    "email": "alice@example.com",
    "status": "ACTIVE",
    "createdAt": 1704067200000
  }
}
```

**Use with SpringLens**:
- `trace_endpoint_sql`: Track indexed query (uses idx_sku)
- `suggest_indexes`: Verify index is used

---

### GET /api/products/category
**Purpose**: Find products by category

**Parameters**:
- `category` (required, string): Product category

**Example**:
```bash
curl "http://localhost:8080/api/products/category?category=Electronics"
```

**Response** (200):
```json
[
  {
    "id": 1,
    "name": "Laptop Pro",
    "sku": "LT-001",
    "category": "Electronics",
    "price": 1299.99,
    "quantity": 5,
    "owner": {
      "id": 1,
      "name": "Alice Johnson",
      ...
    }
  },
  {
    "id": 2,
    "name": "Wireless Mouse",
    "sku": "MS-001",
    "category": "Electronics",
    "price": 29.99,
    "quantity": 50,
    "owner": {
      "id": 1,
      "name": "Alice Johnson",
      ...
    }
  },
  {
    "id": 4,
    "name": "Monitor 4K",
    "sku": "MON-001",
    "category": "Electronics",
    "price": 399.99,
    "quantity": 10,
    "owner": {
      "id": 2,
      "name": "Bob Smith",
      ...
    }
  },
  {
    "id": 5,
    "name": "Mechanical Keyboard",
    "sku": "KB-001",
    "category": "Electronics",
    "price": 149.99,
    "quantity": 25,
    "owner": {
      "id": 3,
      "name": "Carol White",
      ...
    }
  }
]
```

**Use with SpringLens**:
- `trace_endpoint_sql`: Track indexed query (uses idx_category)

---

### GET /api/products/expensive
**Purpose**: Find products above a minimum price (range query)

**Parameters**:
- `minPrice` (required, number): Minimum price threshold

**Example**:
```bash
curl "http://localhost:8080/api/products/expensive?minPrice=100"
```

**Response** (200):
```json
[
  {
    "id": 1,
    "name": "Laptop Pro",
    "sku": "LT-001",
    "category": "Electronics",
    "price": 1299.99,
    "quantity": 5,
    "owner": { ... }
  },
  {
    "id": 4,
    "name": "Monitor 4K",
    "sku": "MON-001",
    "category": "Electronics",
    "price": 399.99,
    "quantity": 10,
    "owner": { ... }
  },
  {
    "id": 5,
    "name": "Mechanical Keyboard",
    "sku": "KB-001",
    "category": "Electronics",
    "price": 149.99,
    "quantity": 25,
    "owner": { ... }
  }
]
```

**Use with SpringLens**:
- `trace_endpoint_sql`: Track indexed range query (uses idx_price)
- `suggest_indexes`: Verify index efficiency
- `explain_sql`: Analyze query execution plan

---

### GET /api/products/with-owners
**Purpose**: Get products with owner names (**N+1 Demo**)

**⚠️ IMPORTANT**: This endpoint intentionally triggers an N+1 query pattern!

**Parameters**: None

**Example**:
```bash
curl http://localhost:8080/api/products/with-owners
```

**Response** (200):
```json
[
  "Laptop Pro (Owner: Alice Johnson)",
  "Wireless Mouse (Owner: Alice Johnson)",
  "USB-C Cable (Owner: Bob Smith)",
  "Monitor 4K (Owner: Bob Smith)",
  "Mechanical Keyboard (Owner: Carol White)",
  "Desk Lamp (Owner: Carol White)",
  "Phone Stand (Owner: David Brown)",
  "Battery Pack (Owner: David Brown)"
]
```

**SQL Queries Executed**:
1. `SELECT p.* FROM products p` (fetches 8 products)
2. `SELECT u.* FROM users u WHERE u.id = 1` (fetch Alice)
3. `SELECT u.* FROM users u WHERE u.id = 2` (fetch Bob)
4. `SELECT u.* FROM users u WHERE u.id = 3` (fetch Carol)
5. `SELECT u.* FROM users u WHERE u.id = 4` (fetch David)

**Total**: 5 queries instead of optimal 1 query with JOIN FETCH

**Use with SpringLens**:
- `trace_endpoint_sql`: **DETECTS N+1 PATTERN** ✅
- `diagnose_endpoint`: **ROOT CAUSE ANALYSIS** ✅
- `explain_sql`: Compare with optimal JOIN query

**For optimal implementation**:
```java
@Query("SELECT p FROM Product p JOIN FETCH p.owner")
List<Product> getProductsOptimized();
```

---

### PATCH /api/products/{productId}/price
**Purpose**: Update product price

**Parameters**:
- `productId` (path): Product ID
- `newPrice` (query): New price

**Example**:
```bash
curl -X PATCH "http://localhost:8080/api/products/1/price?newPrice=1399.99"
```

**Response** (200):
```json
{
  "id": 1,
  "name": "Laptop Pro",
  "sku": "LT-001",
  "category": "Electronics",
  "price": 1399.99,
  "quantity": 5,
  "owner": { ... }
}
```

**Use with SpringLens**:
- `trace_endpoint_sql`: Track UPDATE statement

---

### DELETE /api/products/{productId}
**Purpose**: Delete a product

**Parameters**:
- `productId` (path): Product ID

**Example**:
```bash
curl -X DELETE http://localhost:8080/api/products/9
```

**Response**: No content

**HTTP Status**: 204 No Content

**Use with SpringLens**:
- `trace_endpoint_sql`: Track DELETE statement + FK constraints

---

## Actuator Endpoints

All standard Spring Boot Actuator endpoints are exposed:

### GET /actuator
**Lists all available actuator endpoints**

### GET /actuator/health
**Application health status**

### GET /actuator/metrics
**List of available metrics**

### GET /actuator/loggers
**Logger configuration**

### GET /actuator/threads
**Thread dump**

### GET /actuator/env
**Environment variables and properties**

### GET /actuator/beans
**Registered Spring beans**

### GET /actuator/conditions
**Auto-configuration report**

---

## HTTP Methods

| Method | Purpose | Used by | Count |
|--------|---------|---------|-------|
| `GET` | Retrieve data | Health, List, Search | 8 |
| `POST` | Create data | Create user/product | 2 |
| `PATCH` | Update data | Update status/price | 2 |
| `DELETE` | Remove data | Delete user/product | 2 |

---

## Response Status Codes

| Code | Meaning | Example |
|------|---------|---------|
| 200 | OK | GET /api/users |
| 201 | Created | POST /api/users (with success) |
| 204 | No Content | DELETE /api/users/1 |
| 400 | Bad Request | Invalid parameters |
| 404 | Not Found | User ID doesn't exist |
| 500 | Server Error | Unexpected exception |

---

## Data Types

### User Object
```json
{
  "id": 1,
  "name": "string",
  "email": "string (email format)",
  "status": "ACTIVE|INACTIVE|SUSPENDED",
  "createdAt": "long (milliseconds since epoch)"
}
```

### Product Object
```json
{
  "id": 1,
  "name": "string",
  "sku": "string (unique)",
  "category": "string",
  "price": "double",
  "quantity": "integer",
  "owner": "User object (nested)"
}
```

---

## Common Testing Patterns

### 1. Simple Query
```bash
curl http://localhost:8080/api/users
# Expected: 1 SQL query, 4 rows returned
```

### 2. Filtered Query
```bash
curl "http://localhost:8080/api/products/category?category=Electronics"
# Expected: 1 SQL query, 4 products
```

### 3. N+1 Detection
```bash
curl http://localhost:8080/api/products/with-owners
# Expected: 5 SQL queries (1+4), SpringLens alerts
```

### 4. Index Performance
```bash
curl "http://localhost:8080/api/users/search?email=alice@example.com"
# Expected: Efficient indexed query
```

### 5. Metrics Inspection
```bash
curl http://localhost:8080/actuator/metrics
# Expected: 20+ metrics for analysis
```

---

## Rate Limits & Thresholds

| Resource | Limit | Note |
|----------|-------|------|
| Users | Unlimited | No hard limit in sample |
| Products | Unlimited | No hard limit in sample |
| API Requests | Unlimited | No throttling configured |
| Concurrent Connections | ~10 (H2 default) | Configurable in connection pool |

---

For detailed testing instructions, see `SPRINGLENS-TESTING.md`.
