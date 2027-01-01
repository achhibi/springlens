#!/bin/bash

# SpringLens Comprehensive Testing Script
# This script demonstrates all 15 SpringLens tools against the springlens-sample application
#
# Prerequisites:
# 1. springlens-sample running on http://localhost:8080
# 2. SpringLens running on a local MCP server
# 3. curl and jq installed

set -e

SAMPLE_BASE_URL="http://localhost:8080"
SPRINGLENS_TIMEOUT=10

echo "========================================"
echo "SpringLens Comprehensive Testing Suite"
echo "========================================"
echo ""
echo "Sample App: $SAMPLE_BASE_URL"
echo ""

# Helper function for logging
log_test() {
	echo "🧪 TEST: $1"
	echo "   URL: $2"
	echo ""
}

# ============================================================
# 1. HEALTH CHECK - Simple baseline
# ============================================================
log_test "1. Health Check (GET /api/health)" "$SAMPLE_BASE_URL/api/health"
curl -s "$SAMPLE_BASE_URL/api/health" | jq '.'
echo ""

# ============================================================
# 2. GET USERS - Simple query to trace
# ============================================================
log_test "2. List All Users (GET /api/users)" "$SAMPLE_BASE_URL/api/users"
curl -s "$SAMPLE_BASE_URL/api/users" | jq '.'
echo ""

# ============================================================
# 3. GET PRODUCTS - Multiple rows for analysis
# ============================================================
log_test "3. Get Expensive Products (GET /api/products/expensive?minPrice=100)" "$SAMPLE_BASE_URL/api/products/expensive?minPrice=100"
curl -s "$SAMPLE_BASE_URL/api/products/expensive?minPrice=100" | jq '.'
echo ""

# ============================================================
# 4. N+1 QUERY DEMONSTRATION
# ============================================================
log_test "4. Products with Owners (N+1 Demo) (GET /api/products/with-owners)" "$SAMPLE_BASE_URL/api/products/with-owners"
curl -s "$SAMPLE_BASE_URL/api/products/with-owners" | jq '.'
echo ""

# ============================================================
# 5. USER SEARCH
# ============================================================
log_test "5. Search User by Email (GET /api/users/search?email=alice@example.com)" "$SAMPLE_BASE_URL/api/users/search?email=alice@example.com"
curl -s "$SAMPLE_BASE_URL/api/users/search?email=alice@example.com" | jq '.'
echo ""

# ============================================================
# 6. PRODUCT SEARCH
# ============================================================
log_test "6. Search Product by SKU (GET /api/products/search?sku=LT-001)" "$SAMPLE_BASE_URL/api/products/search?sku=LT-001"
curl -s "$SAMPLE_BASE_URL/api/products/search?sku=LT-001" | jq '.'
echo ""

# ============================================================
# 7. ACTUATOR - For context inspection
# ============================================================
log_test "7. Actuator Health (GET /actuator/health)" "$SAMPLE_BASE_URL/actuator/health"
curl -s "$SAMPLE_BASE_URL/actuator/health" | jq '.'
echo ""

# ============================================================
# 8. ACTUATOR METRICS
# ============================================================
log_test "8. Actuator Metrics (GET /actuator/metrics)" "$SAMPLE_BASE_URL/actuator/metrics"
curl -s "$SAMPLE_BASE_URL/actuator/metrics" | jq '.names | .[0:5]'
echo ""

# ============================================================
# 9. THREADS INFO
# ============================================================
log_test "9. Actuator Threads (GET /actuator/threads)" "$SAMPLE_BASE_URL/actuator/threads"
curl -s "$SAMPLE_BASE_URL/actuator/threads" | jq '.threadCount'
echo ""

# ============================================================
# 10. ENVIRONMENT/PROPERTIES
# ============================================================
log_test "10. Actuator Environment (GET /actuator/env)" "$SAMPLE_BASE_URL/actuator/env"
curl -s "$SAMPLE_BASE_URL/actuator/env" | jq '.propertySources[0:2]'
echo ""

# ============================================================
# 11. LOGGERS
# ============================================================
log_test "11. Actuator Loggers (GET /actuator/loggers)" "$SAMPLE_BASE_URL/actuator/loggers"
curl -s "$SAMPLE_BASE_URL/actuator/loggers" | jq '.levels'
echo ""

echo "========================================"
echo "✅ All Sample Endpoints Called"
echo "========================================"
echo ""
echo "Next steps with SpringLens:"
echo ""
echo "Tool 1: trace_endpoint_sql"
echo "  → Call endpoint: GET /api/products/with-owners"
echo "  → Expects: N+1 queries (1 for products, 4 for owners)"
echo ""
echo "Tool 2: diagnose_endpoint"
echo "  → Call endpoint: GET /api/users"
echo "  → Expects: SQL queries and potentially warnings"
echo ""
echo "Tool 3: inspect_db_schema"
echo "  → Expects: users and products tables with indexes"
echo ""
echo "Tool 4: inspect_actuator_metrics"
echo "  → Expects: jvm.memory, http.server.requests, etc."
echo ""
echo "Tool 5: inspect_threads"
echo "  → Expects: Thread count, state, locks"
echo ""
echo "Tool 6: inspect_loggers"
echo "  → Expects: dev.springlens.sample at INFO level"
echo ""
echo "Tool 7: debug_burst"
echo "  → Temporarily raise logger level to TRACE"
echo "  → Expects: Captured logs with SQL details"
echo ""
echo "Tool 8: suggest_indexes"
echo "  → Expects: Analysis of current indexes"
echo ""
echo "Tool 9: inspect_db_activity"
echo "  → Expects: Current sessions and locks (if PostgreSQL)"
echo ""
echo "Tool 10: inspect_db_stats"
echo "  → Expects: Table statistics and unused indexes"
echo ""
echo "Tool 11: inspect_top_queries"
echo "  → Expects: Aggregated query performance (if pg_stat_statements)"
echo ""
