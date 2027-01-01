package dev.springlens.service;

import java.sql.ResultSet;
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

import dev.springlens.json.JsonNodes;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.PostgresDialect;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code inspect_db_activity} tool: photographs active or open-transaction PostgreSQL
 * sessions, long queries and blocking chains, from two read-only queries on {@code pg_stat_activity}
 * and {@code pg_locks}.
 *
 * <p>No user parameter is concatenated into the SQL: {@code minDurationMs},
 * {@code includeIdleInTransaction} and {@code maxRows} are applied in Java after loading. The
 * query text is normalized by {@link SqlNormalizer} (literals replaced by {@code ?})
 * then truncated to 2 000 characters; it is deliberately not remasked afterwards, because masking
 * after normalization would destroy the placeholders {@code ?} (e.g. {@code token = ?}).
 * Only session metadata is masked. {@code <insufficient privilege>} messages are kept as-is.
 * Sessions are sorted by descending duration then by PID.</p>
 */
@Service
public class DbActivityService {

    /** Nombre maximal de sessions renvoyées. */
    public static final int MAX_ROWS = 200;

    /** Nombre maximal de sessions renvoyées par défaut. */
    public static final int DEFAULT_ROWS = 50;

    /** Nombre maximal d'arêtes de blocage renvoyées. */
    public static final int MAX_BLOCKING_EDGES = 100;

    /** Durée minimale maximale acceptée pour {@code minDurationMs} (24 heures). */
    public static final int MAX_MIN_DURATION_MS = 86_400_000;

    private static final int MAX_QUERY_CHARS = 2_000;

    /** Defensive cap on the rows read from each catalogue query. */
    private static final int MAX_LOADED_ROWS = 5_000;

    private static final int FETCH_SIZE = 200;

    private final ReadOnlyJdbcExecutor jdbcExecutor;
    private final JsonMapper jsonMapper;
    private final DatabaseDialect dialect;

    /**
     * Creates the activity inspection service.
     *
     * @param jdbcExecutor strictly read-only JDBC executor
     * @param jsonMapper Jackson mapper used to construct the response
     * @param dialect active database dialect providing the activity and blocking SQL
     */
    @Autowired
    public DbActivityService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper, DatabaseDialect dialect) {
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
    public DbActivityService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper) {
        this(jdbcExecutor, jsonMapper, Objects.requireNonNullElseGet(jdbcExecutor.dialect(), PostgresDialect::new));
    }

    private record ActivityRow(int pid, String database, String user, String applicationName, String clientAddr,
            String state, String waitEventType, String waitEvent, long durationMs, String query) {
    }

    private record BlockingRow(int blockedPid, int blockingPid, String blockedMode, String blockingMode,
            String lockType, String blockedQuery, String blockingQuery) {
    }

    private record ActivityData(List<ActivityRow> sessions, List<BlockingRow> edges) {
    }

/**
 * Inspects PostgreSQL activity and blocking chains.
 *
 * @param minDurationMs minimum duration in milliseconds (0 to {@value #MAX_MIN_DURATION_MS}, default 0)
 * @param includeIdleInTransaction {@code true} (or {@code null}) to include {@code idle in transaction} sessions
 * @param maxRows maximum number of sessions returned (1 to {@value #MAX_ROWS}, default 50)
 * @return the compact JSON response (counters, sessions, blocking edges)
 */
    public ObjectNode inspect(Integer minDurationMs, Boolean includeIdleInTransaction, Integer maxRows) {
        int minDuration = ToolArguments.boundedInt(minDurationMs, 0, 0, MAX_MIN_DURATION_MS, "minDurationMs");
        boolean includeIdle = ToolArguments.defaultBoolean(includeIdleInTransaction, true);
        int limit = ToolArguments.boundedInt(maxRows, DEFAULT_ROWS, 1, MAX_ROWS, "maxRows");

        ActivityData data = jdbcExecutor.execute(this::load);
        List<ActivityRow> matched = new ArrayList<>();
        int active = 0;
        int idleInTransaction = 0;
        for (ActivityRow row : data.sessions()) {
            boolean idle = isIdleInTransaction(row.state());
            if (idle && !includeIdle) {
                continue;
            }
            if (row.durationMs() < minDuration) {
                continue;
            }
            matched.add(row);
            if (idle) {
                idleInTransaction++;
            }
            else if ("active".equalsIgnoreCase(row.state())) {
                active++;
            }
        }
        matched.sort(Comparator.comparingLong(ActivityRow::durationMs).reversed().thenComparingInt(ActivityRow::pid));
        int returned = Math.min(matched.size(), limit);

        ObjectNode out = jsonMapper.createObjectNode();
        ObjectNode filters = out.putObject("filters");
        filters.put("minDurationMs", minDuration);
        filters.put("includeIdleInTransaction", includeIdle);
        filters.put("maxRows", limit);

        ObjectNode counts = out.putObject("counts");
        counts.put("sessionsLoaded", data.sessions().size());
        counts.put("matched", matched.size());
        counts.put("returned", returned);
        counts.put("active", active);
        counts.put("idleInTransaction", idleInTransaction);
        counts.put("blockingEdges", data.edges().size());
        out.put("truncated", matched.size() > limit || data.edges().size() > MAX_BLOCKING_EDGES);

        ObjectNode blocking = out.putObject("blocking");
        blocking.put("totalCount", data.edges().size());
        blocking.put("truncated", data.edges().size() > MAX_BLOCKING_EDGES);
        ArrayNode edgesArray = blocking.putArray("edges");
        int edgeCount = Math.min(data.edges().size(), MAX_BLOCKING_EDGES);
        for (int i = 0; i < edgeCount; i++) {
            BlockingRow edge = data.edges().get(i);
            ObjectNode node = edgesArray.addObject();
            node.put("blockedPid", edge.blockedPid());
            node.put("blockingPid", edge.blockingPid());
            JsonNodes.putIfNotNull(node, "lockType", mask(edge.lockType(), 100));
            JsonNodes.putIfNotNull(node, "blockedMode", mask(edge.blockedMode(), 100));
            JsonNodes.putIfNotNull(node, "blockingMode", mask(edge.blockingMode(), 100));
            String blockedQuery = normalizeQuery(edge.blockedQuery());
            if (blockedQuery != null) {
                node.put("blockedQuery", blockedQuery);
            }
            String blockingQuery = normalizeQuery(edge.blockingQuery());
            if (blockingQuery != null) {
                node.put("blockingQuery", blockingQuery);
            }
        }

        ArrayNode sessions = out.putArray("sessions");
        for (int i = 0; i < returned; i++) {
            ActivityRow row = matched.get(i);
            ObjectNode session = sessions.addObject();
            session.put("pid", row.pid());
            JsonNodes.putIfNotNull(session, "database", mask(row.database(), 200));
            JsonNodes.putIfNotNull(session, "user", mask(row.user(), 200));
            JsonNodes.putIfNotNull(session, "applicationName", mask(row.applicationName(), 200));
            JsonNodes.putIfNotNull(session, "clientAddr", mask(row.clientAddr(), 200));
            JsonNodes.putIfNotNull(session, "state", mask(row.state(), 100));
            JsonNodes.putIfNotNull(session, "waitEventType", mask(row.waitEventType(), 100));
            JsonNodes.putIfNotNull(session, "waitEvent", mask(row.waitEvent(), 200));
            session.put("durationMs", row.durationMs());
            String query = normalizeQuery(row.query());
            if (query != null) {
                session.put("query", query);
            }
        }
        return out;
    }

    private ActivityData load(java.sql.Connection connection) throws Exception {
        List<ActivityRow> sessions = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(dialect.getActivitySql())) {
            statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
            statement.setFetchSize(FETCH_SIZE);
            statement.setMaxRows(MAX_LOADED_ROWS);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    sessions.add(new ActivityRow(rs.getInt("pid"), rs.getString("datname"), rs.getString("usename"),
                            rs.getString("application_name"), rs.getString("client_addr"), rs.getString("state"),
                            rs.getString("wait_event_type"), rs.getString("wait_event"),
                            durationMillis(rs.getObject("duration_ms")), rs.getString("query")));
                }
            }
        }
        Map<String, BlockingRow> uniqueEdges = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(dialect.getBlockingSql())) {
            statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
            statement.setFetchSize(FETCH_SIZE);
            statement.setMaxRows(MAX_LOADED_ROWS);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    BlockingRow edge = new BlockingRow(rs.getInt("blocked_pid"), rs.getInt("blocking_pid"),
                            rs.getString("blocked_mode"), rs.getString("blocking_mode"), rs.getString("lock_type"),
                            rs.getString("blocked_query"), rs.getString("blocking_query"));
                    String key = edge.blockedPid() + "\u0000" + edge.blockingPid() + "\u0000"
                            + edge.lockType() + "\u0000" + edge.blockedMode() + "\u0000" + edge.blockingMode();
                    uniqueEdges.putIfAbsent(key, edge);
                }
            }
        }
        return new ActivityData(List.copyOf(sessions), List.copyOf(uniqueEdges.values()));
    }

    private static long durationMillis(Object value) {
        if (value instanceof Number number) {
            return Math.max(0L, Math.round(number.doubleValue()));
        }
        if (value == null) {
            return 0L;
        }
        try {
            return Math.max(0L, Math.round(Double.parseDouble(value.toString())));
        }
        catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static boolean isIdleInTransaction(String state) {
        return state != null && state.trim().toLowerCase(Locale.ROOT).startsWith("idle in transaction");
    }

    private static String normalizeQuery(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("<insufficient privilege>")) {
            return "<insufficient privilege>";
        }
        // La normalisation retire les littéraux ; masquer le résultat après aurait détruit
        // les placeholders (ex. "token = ?" serait lu comme une paire clé/valeur).
        String normalized = SqlNormalizer.normalize(trimmed);
        return ToolArguments.truncate(normalized, MAX_QUERY_CHARS);
    }

    private static String mask(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return ToolArguments.maskAndTruncate(value, maxLength);
    }
}
