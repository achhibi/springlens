package dev.springlens.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregates normalized SQL queries and reports potential N+1 patterns.
 *
 * <p>A query is only reported when it has been executed strictly more than
 * {@link #DEFAULT_THRESHOLD} times ({@code count > 3}, i.e., 4 or more). The reported
 * count is always the exact count.</p>
 */
public final class NPlusOneDetector {

    /** Threshold above which a repeated query triggers an N+1 alert. */
    public static final int DEFAULT_THRESHOLD = 3;

    private NPlusOneDetector() {
    }

    /**
     * Normalized query and its execution count.
     *
     * @param sql normalized SQL (literals replaced with {@code ?})
     * @param count exact execution count
     */
    public record QueryCount(String sql, int count) {
    }

    /**
     * N+1 alert for a query executed more than {@value #DEFAULT_THRESHOLD} times.
     *
     * @param sql normalized SQL
     * @param count exact execution count
     */
    public record Alert(String sql, int count) {
    }

    /**
     * Counts occurrences of each normalized query, sorted by descending count then ascending
     * SQL. Null or blank values are ignored.
     *
     * @param normalizedQueries normalized queries in execution order, possibly {@code null}
     * @return the aggregated immutable list, never {@code null}
     */
    public static List<QueryCount> aggregate(List<String> normalizedQueries) {
        if (normalizedQueries == null || normalizedQueries.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String query : normalizedQueries) {
            if (query == null || query.isBlank()) {
                continue;
            }
            counts.merge(query, 1, Integer::sum);
        }
        List<QueryCount> result = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            result.add(new QueryCount(entry.getKey(), entry.getValue()));
        }
        result.sort(Comparator.comparingInt(QueryCount::count).reversed().thenComparing(QueryCount::sql));
        return List.copyOf(result);
    }

    /**
     * Returns alerts for aggregated queries whose count strictly exceeds
     * {@value #DEFAULT_THRESHOLD}. The input order is preserved.
     *
     * @param counts aggregated queries, possibly {@code null}
     * @return the alert list, never {@code null}
     */
    public static List<Alert> alerts(List<QueryCount> counts) {
        if (counts == null || counts.isEmpty()) {
            return List.of();
        }
        List<Alert> alerts = new ArrayList<>();
        for (QueryCount count : counts) {
            if (count.count() > DEFAULT_THRESHOLD) {
                alerts.add(new Alert(count.sql(), count.count()));
            }
        }
        return List.copyOf(alerts);
    }

    /**
     * Shortcut combining {@link #aggregate(List)} and {@link #alerts(List)}.
     *
     * @param normalizedQueries normalized queries in execution order
     * @return the alert list, never {@code null}
     */
    public static List<Alert> alertsFromQueries(List<String> normalizedQueries) {
        return alerts(aggregate(normalizedQueries));
    }
}
