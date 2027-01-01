package dev.springlens.service;

import java.sql.ResultSet;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import dev.springlens.json.JsonNodes;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.PostgresDialect;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code inspect_db_stats} tool: exposes PostgreSQL accumulator statistics per table
 * ({@code pg_stat_user_tables}) and per index ({@code pg_stat_user_indexes}),
 * including sizes, sequential scan and index scan counters, dead tuples and never-used indexes.
 *
 * <p>Two fixed read-only queries are executed via {@link ReadOnlyJdbcExecutor};
 * no user parameter is concatenated into the SQL. The table filter and unused index inclusion
 * are applied in Java after loading. Constraint indexes (primary key or unique) are still
 * reported as unused if their scan counter is zero, but are marked
 * {@code constraintBacked=true} and {@code droppable=false} to avoid confusion with a simply redundant index.</p>
 */
@Service
public class DbStatsService {

    /** Nombre maximal de tables renvoyées. */
    public static final int MAX_TABLES = 200;

    /** Nombre maximal d'index inutilisés détaillés renvoyés. */
    public static final int MAX_UNUSED_INDEXES = 200;

    private static final int MAX_NAME_CHARS = 200;

    /** Defensive cap on the rows read from each statistics query. */
    private static final int MAX_LOADED_ROWS = 20_000;

    private static final int FETCH_SIZE = 500;

    private final ReadOnlyJdbcExecutor jdbcExecutor;
    private final JsonMapper jsonMapper;
    private final DatabaseDialect dialect;

    /**
     * Creates the statistics inspection service.
     *
     * @param jdbcExecutor strictly read-only JDBC executor
     * @param jsonMapper Jackson mapper used to construct the response
     * @param dialect active database dialect providing the statistics SQL
     */
    @Autowired
    public DbStatsService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper, DatabaseDialect dialect) {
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
    public DbStatsService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper) {
        this(jdbcExecutor, jsonMapper, Objects.requireNonNullElseGet(jdbcExecutor.dialect(), PostgresDialect::new));
    }

    private record TableStats(String schema, String table, Long seqScans, Long seqTuplesRead, Long indexScans,
            Long indexTuplesFetched, Long liveTuples, Long deadTuples, Long modificationsSinceAnalyze,
            String lastVacuum, String lastAutovacuum, String lastAnalyze, String lastAutoanalyze,
            Long totalBytes, Long tableBytes, Long indexBytes) {
    }

    private record IndexStats(String schema, String table, String index, Long indexScans, Long indexTuplesRead,
            Long indexTuplesFetched, Long indexBytes, boolean unique, boolean primary) {

        boolean unused() {
            return indexScans != null && indexScans == 0L;
        }

        boolean constraintBacked() {
            return unique || primary;
        }
    }

    private record StatsData(List<TableStats> tables, List<IndexStats> indexes) {
    }

/**
 * Inspects the target application's table and index statistics.
 *
 * @param tableFilter optional case-insensitive filter on {@code schema.table} or table name
 * @param includeUnusedIndexes {@code true} (or {@code null}) to include the list of never-scanned indexes
 * @return the compact JSON response (counters, tables, unused indexes)
 * @throws dev.springlens.SpringLensException code
 *         {@link dev.springlens.ErrorCodes#FILTER_TOO_LONG} if the filter is too long, or
 *         standard JDBC/configuration error
 */
    public ObjectNode inspect(String tableFilter, Boolean includeUnusedIndexes) {
        String filter = ToolArguments.optionalFilter(tableFilter, ToolArguments.MAX_FILTER_LENGTH);
        boolean withUnused = ToolArguments.defaultBoolean(includeUnusedIndexes, true);

        StatsData data = jdbcExecutor.execute(this::load);
        String lowerFilter = filter == null ? null : filter.toLowerCase(Locale.ROOT);

        List<TableStats> matchedTables = new ArrayList<>();
        for (TableStats table : data.tables()) {
            if (matches(lowerFilter, table.schema(), table.table())) {
                matchedTables.add(table);
            }
        }

        List<IndexStats> matchedIndexes = new ArrayList<>();
        int unusedCount = 0;
        for (IndexStats index : data.indexes()) {
            if (!matches(lowerFilter, index.schema(), index.table())) {
                continue;
            }
            if (index.unused()) {
                unusedCount++;
                if (withUnused) {
                    matchedIndexes.add(index);
                }
            }
        }

        int returnedTables = Math.min(matchedTables.size(), MAX_TABLES);
        int returnedUnused = withUnused ? Math.min(matchedIndexes.size(), MAX_UNUSED_INDEXES) : 0;
        boolean unusedTruncated = withUnused && matchedIndexes.size() > MAX_UNUSED_INDEXES;
        ObjectNode out = jsonMapper.createObjectNode();
        ObjectNode filters = out.putObject("filters");
        JsonNodes.putIfNotNull(filters, "tableFilter", filter);
        filters.put("includeUnusedIndexes", withUnused);

        ObjectNode counts = out.putObject("counts");
        counts.put("tablesLoaded", data.tables().size());
        counts.put("tablesMatched", matchedTables.size());
        counts.put("tablesReturned", returnedTables);
        counts.put("unusedIndexes", unusedCount);
        counts.put("unusedIndexesReturned", returnedUnused);
        out.put("truncated", matchedTables.size() > MAX_TABLES || unusedTruncated);
        out.put("unusedIndexesTruncated", unusedTruncated);

        ArrayNode tables = out.putArray("tables");
        for (int i = 0; i < returnedTables; i++) {
            tables.add(projectTable(matchedTables.get(i)));
        }

        ArrayNode unused = out.putArray("unusedIndexes");
        for (int i = 0; i < returnedUnused; i++) {
            unused.add(projectUnusedIndex(matchedIndexes.get(i)));
        }
        return out;
    }

    private StatsData load(java.sql.Connection connection) throws Exception {
        List<TableStats> tables = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(dialect.getStatsTablesSql())) {
            statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
            statement.setFetchSize(FETCH_SIZE);
            statement.setMaxRows(MAX_LOADED_ROWS);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    tables.add(new TableStats(rs.getString("schemaname"), rs.getString("relname"),
                            nullableLong(rs, "seq_scan"), nullableLong(rs, "seq_tup_read"),
                            nullableLong(rs, "idx_scan"), nullableLong(rs, "idx_tup_fetch"),
                            nullableLong(rs, "n_live_tup"), nullableLong(rs, "n_dead_tup"),
                            nullableLong(rs, "n_mod_since_analyze"),
                            timestampText(rs, "last_vacuum"), timestampText(rs, "last_autovacuum"),
                            timestampText(rs, "last_analyze"), timestampText(rs, "last_autoanalyze"),
                            nullableLong(rs, "total_bytes"), nullableLong(rs, "table_bytes"),
                            nullableLong(rs, "index_bytes")));
                }
            }
        }
        List<IndexStats> indexes = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(dialect.getStatsIndexesSql())) {
            statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
            statement.setFetchSize(FETCH_SIZE);
            statement.setMaxRows(MAX_LOADED_ROWS);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    indexes.add(new IndexStats(rs.getString("schemaname"), rs.getString("tablename"),
                            rs.getString("indexrelname"), nullableLong(rs, "idx_scan"),
                            nullableLong(rs, "idx_tup_read"), nullableLong(rs, "idx_tup_fetch"),
                            nullableLong(rs, "index_bytes"), rs.getBoolean("indisunique"),
                            rs.getBoolean("indisprimary")));
                }
            }
        }
        return new StatsData(List.copyOf(tables), List.copyOf(indexes));
    }

    private ObjectNode projectTable(TableStats table) {
        ObjectNode node = jsonMapper.createObjectNode();
        node.put("schema", mask(table.schema()));
        node.put("table", mask(table.table()));
        putLong(node, "seqScans", table.seqScans());
        putLong(node, "seqTuplesRead", table.seqTuplesRead());
        putLong(node, "indexScans", table.indexScans());
        putLong(node, "indexTuplesFetched", table.indexTuplesFetched());
        putLong(node, "liveTuples", table.liveTuples());
        putLong(node, "deadTuples", table.deadTuples());
        double deadRatio = deadTupleRatio(table);
        node.put("deadTupleRatio", deadRatio);
        putLong(node, "modificationsSinceAnalyze", table.modificationsSinceAnalyze());
        putLong(node, "totalBytes", table.totalBytes());
        putLong(node, "tableBytes", table.tableBytes());
        putLong(node, "indexBytes", table.indexBytes());
        JsonNodes.putNullableText(node, "lastVacuum", table.lastVacuum());
        JsonNodes.putNullableText(node, "lastAutovacuum", table.lastAutovacuum());
        JsonNodes.putNullableText(node, "lastAnalyze", table.lastAnalyze());
        JsonNodes.putNullableText(node, "lastAutoanalyze", table.lastAutoanalyze());
        return node;
    }

    private ObjectNode projectUnusedIndex(IndexStats index) {
        ObjectNode node = jsonMapper.createObjectNode();
        node.put("schema", mask(index.schema()));
        node.put("table", mask(index.table()));
        node.put("index", mask(index.index()));
        putLong(node, "indexScans", index.indexScans());
        putLong(node, "indexTuplesRead", index.indexTuplesRead());
        putLong(node, "indexTuplesFetched", index.indexTuplesFetched());
        putLong(node, "indexBytes", index.indexBytes());
        node.put("unique", index.unique());
        node.put("primary", index.primary());
        node.put("constraintBacked", index.constraintBacked());
        node.put("droppable", !index.constraintBacked());
        return node;
    }

    private static double deadTupleRatio(TableStats table) {
        long live = table.liveTuples() == null ? 0L : table.liveTuples();
        long dead = table.deadTuples() == null ? 0L : table.deadTuples();
        if (live + dead <= 0) {
            return 0.0;
        }
        return Math.round((dead * 10_000.0) / (live + dead)) / 10_000.0;
    }

    private static boolean matches(String lowerFilter, String schema, String table) {
        if (lowerFilter == null) {
            return true;
        }
        String tableName = table == null ? "" : table.toLowerCase(Locale.ROOT);
        String qualified = (schema == null ? "" : schema.toLowerCase(Locale.ROOT)) + "." + tableName;
        return qualified.contains(lowerFilter) || tableName.contains(lowerFilter);
    }

    private static void putLong(ObjectNode node, String field, Long value) {
        if (value == null) {
            node.putNull(field);
        }
        else {
            node.put(field, value);
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws java.sql.SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.valueOf(value.toString());
        }
        catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String timestampText(ResultSet rs, String column) throws java.sql.SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant().toString();
    }

    private static String mask(String value) {
        if (value == null) {
            return null;
        }
        String masked = SecretMasker.maskText(value);
        return masked.length() > MAX_NAME_CHARS ? masked.substring(0, MAX_NAME_CHARS) : masked;
    }
}
