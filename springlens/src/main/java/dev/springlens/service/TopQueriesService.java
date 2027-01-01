package dev.springlens.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.PostgresDialect;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code inspect_top_queries} tool: reads the {@code pg_stat_statements} extension
 * view and ranks SQL queries by total or average execution time.
 *
 * <p>The SQL query is fixed (no user parameter concatenated) and executes in a read-only transaction
 * via {@link ReadOnlyJdbcExecutor}. Lines are aggregated in Java by normalized query
 * ({@link SqlNormalizer}), filtered by minimum call count, sorted and capped. Query text is masked
 * by {@link SecretMasker} and truncated. If the {@code pg_stat_statements} view is absent or the
 * extension is not loaded, the PostgreSQL error is translated to {@link ErrorCodes#PG_STAT_STATEMENTS_UNAVAILABLE}.</p>
 */
@Service
public class TopQueriesService {

    /** Nombre maximal de requêtes renvoyées. */
    public static final int MAX_LIMIT = 100;

    /** Nombre de requêtes renvoyées par défaut. */
    public static final int DEFAULT_LIMIT = 20;

    /** Nombre d'appels minimal par défaut. */
    public static final int DEFAULT_MIN_CALLS = 1;

    /** Valeur maximale acceptée pour {@code minCalls}. */
    public static final int MAX_MIN_CALLS = 1_000_000_000;

    /** Longueur maximale du texte normalisé d'une requête. */
    public static final int MAX_QUERY_CHARS = 2_000;

    /**
     * Number of statement rows requested from the catalogue (bound as the {@code ?} parameter of the dialect
     * query). Rows are aggregated by normalized text in Java, so the cap is generous but bounded.
     */
    static final int MAX_LOADED_ROWS = 5_000;

    private static final int FETCH_SIZE = 500;

    private final ReadOnlyJdbcExecutor jdbcExecutor;
    private final JsonMapper jsonMapper;
    private final DatabaseDialect dialect;

    /**
     * Creates the top expensive queries inspection service.
     *
     * @param jdbcExecutor strictly read-only JDBC executor
     * @param jsonMapper Jackson mapper used to construct the response
     * @param dialect active database dialect providing the top-queries SQL
     */
    @Autowired
    public TopQueriesService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper, DatabaseDialect dialect) {
        this.jdbcExecutor = jdbcExecutor;
        this.jsonMapper = jsonMapper;
        this.dialect = dialect;
    }

    /**
     * Creates the service using the dialect of the executor (PostgreSQL if it has none).
     *
     * @param jdbcExecutor strictly read-only JDBC executor
     * @param jsonMapper Jackson mapper used to construct the response
     */
    public TopQueriesService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper) {
        this(jdbcExecutor, jsonMapper, Objects.requireNonNullElseGet(jdbcExecutor.dialect(), PostgresDialect::new));
    }

    private record RawQuery(String queryId, String query, long calls, double totalTimeMs, double meanTimeMs,
            long rows) {
    }

    private static final class Aggregate {
        long calls;
        double totalTimeMs;
        long rows;

        void add(RawQuery query) {
            calls += query.calls();
            totalTimeMs += query.totalTimeMs();
            rows += query.rows();
        }

        double meanTimeMs() {
            return calls <= 0 ? 0.0 : totalTimeMs / calls;
        }
    }

    private record QuerySummary(String query, long calls, double totalTimeMs, double meanTimeMs, long rows,
            boolean queryTruncated) {
    }

/**
 * Inspects the most expensive recorded queries from {@code pg_stat_statements}.
 *
 * @param orderBy sorting criterion: {@code totalTime} (default, case-insensitive) or
 *        {@code meanTime}
 * @param minCalls minimum number of calls to retain a query (1 to {@value #MAX_MIN_CALLS}, default 1)
 * @param limit maximum number of queries returned (1 to {@value #MAX_LIMIT}, default 20)
 * @return the compact JSON response
 * @throws SpringLensException code {@link ErrorCodes#INVALID_ARGUMENT} for an invalid argument,
 *         {@link ErrorCodes#PG_STAT_STATEMENTS_UNAVAILABLE} if the view or extension is unavailable,
 *         or standard JDBC/configuration error
 */
    public ObjectNode inspect(String orderBy, Integer minCalls, Integer limit) {
        String normalizedOrder = normalizeOrder(orderBy);
        int minimumCalls = ToolArguments.boundedInt(minCalls, DEFAULT_MIN_CALLS, 1, MAX_MIN_CALLS, "minCalls");
        int maxLimit = ToolArguments.boundedInt(limit, DEFAULT_LIMIT, 1, MAX_LIMIT, "limit");

        List<RawQuery> rawQueries;
        try {
            rawQueries = jdbcExecutor.execute(this::load);
        }
        catch (SpringLensException ex) {
            if (isUnavailable(ex)) {
                throw new SpringLensException(ErrorCodes.PG_STAT_STATEMENTS_UNAVAILABLE,
                        "pg_stat_statements is not available: " + ex.getMessage(),
                        "Install the extension (CREATE EXTENSION pg_stat_statements), preload it with "
                                + "shared_preload_libraries='pg_stat_statements', restart PostgreSQL, then retry.");
            }
            throw ex;
        }

        Map<String, Aggregate> aggregates = new LinkedHashMap<>();
        boolean queryTruncated = false;
        for (RawQuery raw : rawQueries) {
            String normalized = normalizeQuery(raw.query());
            if (normalized == null) {
                continue;
            }
            String masked = ToolArguments.maskAndTruncate(normalized, MAX_QUERY_CHARS);
            if (SecretMasker.maskText(normalized).length() > MAX_QUERY_CHARS) {
                queryTruncated = true;
            }
            aggregates.computeIfAbsent(masked, key -> new Aggregate()).add(raw);
        }

        List<QuerySummary> matched = new ArrayList<>();
        for (Map.Entry<String, Aggregate> entry : aggregates.entrySet()) {
            Aggregate aggregate = entry.getValue();
            if (aggregate.calls < minimumCalls) {
                continue;
            }
            matched.add(new QuerySummary(entry.getKey(), aggregate.calls, round3(aggregate.totalTimeMs),
                    round3(aggregate.meanTimeMs()), aggregate.rows, queryTruncated));
        }
        if ("meanTime".equals(normalizedOrder)) {
            matched.sort(Comparator.comparingDouble(QuerySummary::meanTimeMs).reversed()
                    .thenComparing(Comparator.comparingDouble(QuerySummary::totalTimeMs).reversed())
                    .thenComparing(QuerySummary::query));
        }
        else {
            matched.sort(Comparator.comparingDouble(QuerySummary::totalTimeMs).reversed()
                    .thenComparing(Comparator.comparingDouble(QuerySummary::meanTimeMs).reversed())
                    .thenComparing(QuerySummary::query));
        }

        int returned = Math.min(matched.size(), maxLimit);
        ObjectNode out = jsonMapper.createObjectNode();
        out.put("orderBy", normalizedOrder);
        ObjectNode filters = out.putObject("filters");
        filters.put("minCalls", minimumCalls);
        filters.put("limit", maxLimit);
        out.put("rowsLoaded", rawQueries.size());
        out.put("distinctQueryCount", aggregates.size());
        out.put("matchedCount", matched.size());
        out.put("count", returned);
        out.put("truncated", matched.size() > maxLimit || queryTruncated);
        out.put("queryTruncated", queryTruncated);
        out.put("normalized", true);
        ArrayNode queries = out.putArray("queries");
        for (int i = 0; i < returned; i++) {
            QuerySummary summary = matched.get(i);
            ObjectNode node = queries.addObject();
            node.put("query", summary.query());
            node.put("calls", summary.calls());
            node.put("totalTimeMs", summary.totalTimeMs());
            node.put("meanTimeMs", summary.meanTimeMs());
            node.put("rows", summary.rows());
        }
        return out;
    }

    private List<RawQuery> load(java.sql.Connection connection) throws Exception {
        List<RawQuery> queries = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(dialect.getTopQueriesSql())) {
            statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
            statement.setFetchSize(FETCH_SIZE);
            statement.setMaxRows(MAX_LOADED_ROWS);
            statement.setInt(1, MAX_LOADED_ROWS);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String query = rs.getString("query");
                    if (query == null || query.isBlank()) {
                        continue;
                    }
                    queries.add(new RawQuery(rs.getString("query_id"), query, rs.getLong("calls"),
                            rs.getDouble("total_exec_time_ms"), rs.getDouble("mean_exec_time_ms"), rs.getLong("rows_returned")));
                }
            }
        }
        return List.copyOf(queries);
    }

    private static String normalizeQuery(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        String normalized = SqlNormalizer.normalize(query.trim());
        return normalized.isBlank() ? null : normalized;
    }

    private static String normalizeOrder(String orderBy) {
        if (orderBy == null || orderBy.isBlank()) {
            return "totalTime";
        }
        String normalized = orderBy.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "totaltime", "total_time", "total" -> "totalTime";
            case "meantime", "mean_time", "mean" -> "meanTime";
            default -> throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                    "orderBy '" + orderBy + "' is not supported (expected totalTime or meanTime).",
                    "Use orderBy='totalTime' to rank by cumulative execution time, or 'meanTime' for average time per call.");
        };
    }

    private boolean isUnavailable(SpringLensException ex) {
        if (!ErrorCodes.DB_ERROR.equals(ex.getCode())) {
            return false;
        }
        SQLException sqlException = findSqlException(ex);
        if (sqlException != null) {
            return dialect.isObjectUnavailable(sqlException);
        }
        // Fallback when the SQLException cause was not kept.
        String message = ex.getMessage();
        return message != null && (message.contains("SQLState 42P01") || message.contains("SQLState 55000"));
    }

    private static SQLException findSqlException(Throwable throwable) {
        Throwable current = throwable.getCause();
        int depth = 0;
        while (current != null && depth < 32) {
            if (current instanceof SQLException sqlException) {
                return sqlException;
            }
            current = current.getCause();
            depth++;
        }
        return null;
    }

    private static double round3(double value) {
        return Math.round(value * 1_000.0) / 1_000.0;
    }
}
