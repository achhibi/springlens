package dev.springlens.service.schema;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.springlens.service.DbSchemaAnalyzer;
import dev.springlens.service.DbSchemaAnalyzer.IndexInfo;
import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.service.ReadOnlyJdbcExecutor;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.PostgresDialect;

/**
 * Charge les métadonnées du schéma PostgreSQL avec cinq requêtes catalogues en lecture seule.
 *
 * <p>Les requêtes ne portent que sur {@code information_schema}, {@code pg_constraint},
 * {@code pg_attribute}, {@code pg_indexes} et {@code pg_index} ; les schémas système
 * ({@code pg_catalog}, {@code information_schema}, {@code pg_toast*}, {@code pg_temp*}) sont
 * exclus. Aucun filtre utilisateur n'est concaténé au SQL : le filtrage est appliqué en Java par
 * {@link SchemaRenderer}. Chaque requête définit un timeout
 * ({@link ReadOnlyJdbcExecutor#QUERY_TIMEOUT_SECONDS}) et s'exécute dans la transaction lecture
 * seule ouverte par l'exécuteur JDBC.</p>
 *
 * <p>Le statut « index supportant la clé étrangère » est calculé pour <em>toutes</em> les tables,
 * avant tout plafonnement ou filtrage.</p>
 */
@Component
public final class SchemaSnapshotLoader {

    private static final String PRIMARY_KEYS_SQL = """
            SELECT tc.table_schema, tc.table_name, kcu.column_name, kcu.ordinal_position
            FROM information_schema.table_constraints tc
            JOIN information_schema.key_column_usage kcu
              ON kcu.constraint_name = tc.constraint_name
             AND kcu.constraint_schema = tc.constraint_schema
             AND kcu.table_schema = tc.table_schema
             AND kcu.table_name = tc.table_name
            WHERE tc.constraint_type = 'PRIMARY KEY'
              AND tc.table_schema NOT IN ('pg_catalog', 'information_schema')
              AND tc.table_schema NOT LIKE 'pg_toast%'
              AND tc.table_schema NOT LIKE 'pg_temp%'
            ORDER BY tc.table_schema, tc.table_name, kcu.ordinal_position
            """;

    private static final String FOREIGN_KEYS_SQL = """
            SELECT n.nspname AS table_schema,
                   c.relname AS table_name,
                   con.conname AS constraint_name,
                   a.attname AS column_name,
                   u.ordinality AS ordinal_position,
                   rn.nspname AS target_schema,
                   rc.relname AS target_table,
                   ra.attname AS target_column
            FROM pg_constraint con
            JOIN pg_class c ON c.oid = con.conrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_class rc ON rc.oid = con.confrelid
            JOIN pg_namespace rn ON rn.oid = rc.relnamespace
            JOIN LATERAL unnest(con.conkey, con.confkey)
              WITH ORDINALITY AS u(source_attnum, target_attnum, ordinality) ON true
            JOIN pg_attribute a
              ON a.attrelid = con.conrelid AND a.attnum = u.source_attnum
            JOIN pg_attribute ra
              ON ra.attrelid = con.confrelid AND ra.attnum = u.target_attnum
            WHERE con.contype = 'f'
              AND n.nspname NOT IN ('pg_catalog', 'information_schema')
              AND n.nspname NOT LIKE 'pg_toast%'
              AND n.nspname NOT LIKE 'pg_temp%'
            ORDER BY n.nspname, c.relname, con.conname, u.ordinality
            """;

    private static final String INDEXES_SQL = """
            SELECT schemaname, tablename, indexname, indexdef
            FROM pg_indexes
            WHERE schemaname NOT IN ('pg_catalog', 'information_schema')
              AND schemaname NOT LIKE 'pg_toast%'
              AND schemaname NOT LIKE 'pg_temp%'
            ORDER BY schemaname, tablename, indexname
            """;

    private static final String INDEX_FLAGS_SQL = """
            SELECT n.nspname AS schemaname, t.relname AS tablename, ic.relname AS indexname,
                   ix.indisunique, ix.indisvalid
            FROM pg_index ix
            JOIN pg_class ic ON ic.oid = ix.indexrelid
            JOIN pg_class t ON t.oid = ix.indrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname NOT IN ('pg_catalog', 'information_schema')
              AND n.nspname NOT LIKE 'pg_toast%'
              AND n.nspname NOT LIKE 'pg_temp%'
            """;

    /** Time-to-live of a cached snapshot, in nanoseconds (30 seconds). */
    public static final long CACHE_TTL_NANOS = 30_000_000_000L;

    /** Defensive cap on the rows read from each catalogue query. */
    private static final int MAX_ROWS = 200_000;

    private static final int FETCH_SIZE = 1_000;

    private record CachedSnapshot(SchemaSnapshot snapshot, long loadedAtNanos) {
    }

    private final DatabaseDialect dialect;
    private final LongSupplier nanoClock;
    private final long ttlNanos;
    private final ConcurrentHashMap<String, CachedSnapshot> cache = new ConcurrentHashMap<>();

    /**
     * Creates a loader for the active dialect with the default 30 second snapshot cache.
     *
     * @param dialect active database dialect providing the column catalogue query
     */
    @Autowired
    public SchemaSnapshotLoader(DatabaseDialect dialect) {
        this(dialect, System::nanoTime, CACHE_TTL_NANOS);
    }

    /**
     * Creates a PostgreSQL loader (tests and callers without a Spring context).
     */
    public SchemaSnapshotLoader() {
        this(new PostgresDialect());
    }

    /**
     * Creates a loader with an explicit clock and TTL (tests).
     *
     * @param dialect active database dialect
     * @param nanoClock monotonic clock in nanoseconds
     * @param ttlNanos time-to-live of cached snapshots in nanoseconds; {@code 0} disables caching
     */
    public SchemaSnapshotLoader(DatabaseDialect dialect, LongSupplier nanoClock, long ttlNanos) {
        this.dialect = dialect;
        this.nanoClock = nanoClock;
        this.ttlNanos = ttlNanos;
    }

    /**
     * Returns the schema snapshot, reusing a cached one younger than 30 seconds for the same database.
     *
     * <p>The cache key is the normalized JDBC URL and user exposed by the executor; when the executor has no
     * key (not configured), nothing is cached. The cached snapshot is immutable and contains only catalogue
     * metadata, so sharing it between tools is safe.</p>
     *
     * @param executor read-only JDBC executor used on a cache miss
     * @param bypassCache {@code true} to force a reload (the fresh snapshot replaces the cached one)
     * @return the schema snapshot
     */
    public SchemaSnapshot loadCached(ReadOnlyJdbcExecutor executor, boolean bypassCache) {
        String key = ttlNanos > 0 ? executor.cacheKey() : null;
        if (key == null) {
            return executor.execute(this::load);
        }
        long now = nanoClock.getAsLong();
        if (!bypassCache) {
            CachedSnapshot cached = cache.get(key);
            if (cached != null && now - cached.loadedAtNanos() < ttlNanos) {
                return cached.snapshot();
            }
        }
        SchemaSnapshot fresh = executor.execute(this::load);
        cache.put(key, new CachedSnapshot(fresh, nanoClock.getAsLong()));
        return fresh;
    }

    /**
     * Returns the schema snapshot using the cache when it is fresh.
     *
     * @param executor read-only JDBC executor used on a cache miss
     * @return the schema snapshot
     */
    public SchemaSnapshot loadCached(ReadOnlyJdbcExecutor executor) {
        return loadCached(executor, false);
    }

    /**
     * Drops every cached snapshot (explicit refresh).
     */
    public void invalidateCache() {
        cache.clear();
    }

    private static PreparedStatement prepare(Connection connection, String sql) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
            statement.setFetchSize(FETCH_SIZE);
            statement.setMaxRows(MAX_ROWS);
        }
        catch (SQLException | RuntimeException ex) {
            statement.close();
            throw ex;
        }
        return statement;
    }

    private record TableKey(String schema, String table) {
    }

    private record IndexKey(String schema, String table, String index) {
    }

    private record FkKey(String schema, String table, String name) {
    }

    private static final class ColumnBuilder {
        final String name;
        final String type;
        final boolean nullable;
        final String defaultValue;
        boolean primaryKey;

        ColumnBuilder(String name, String type, boolean nullable, String defaultValue) {
            this.name = name;
            this.type = type;
            this.nullable = nullable;
            this.defaultValue = defaultValue;
        }
    }

    private static final class ForeignKeyBuilder {
        final String name;
        final TreeMap<Integer, String> columns = new TreeMap<>();
        String targetSchema;
        String targetTable;
        final TreeMap<Integer, String> targetColumns = new TreeMap<>();
        boolean hasSupportingIndex;

        ForeignKeyBuilder(String name) {
            this.name = name;
        }
    }

    private static final class TableBuilder {
        final String schema;
        final String table;
        final List<ColumnBuilder> columns = new ArrayList<>();
        final List<IndexInfo> indexes = new ArrayList<>();
        final List<ForeignKeyBuilder> foreignKeys = new ArrayList<>();

        TableBuilder(String schema, String table) {
            this.schema = schema;
            this.table = table;
        }
    }

    /**
     * Charge le schéma complet de la base.
     *
     * @param connection connexion JDBC positionnée dans une transaction lecture seule
     * @return un instantané immuable du schéma
     * @throws SQLException si une requête catalogue échoue
     */
    public SchemaSnapshot load(Connection connection) throws SQLException {
        if (!PostgresDialect.NAME.equals(dialect.getName())) {
            // The key, index and foreign key catalogue queries below are PostgreSQL specific.
            throw new SpringLensException(ErrorCodes.UNSUPPORTED_DB,
                    "Schema inspection is not implemented for " + dialect.getName() + " yet.",
                    "Use a PostgreSQL database for inspect_db_schema and suggest_indexes.");
        }
        Map<TableKey, TableBuilder> tables = new LinkedHashMap<>();
        Map<TableKey, List<IndexInfo>> indexesByTable = new LinkedHashMap<>();
        Set<String> primaryKeyColumns = new LinkedHashSet<>();
        Map<FkKey, ForeignKeyBuilder> foreignKeys = new LinkedHashMap<>();
        Map<IndexKey, boolean[]> indexFlags = new LinkedHashMap<>();

        // 1. Colonnes (définissent aussi quelles tables de base existent).
        try (PreparedStatement statement = prepare(connection, dialect.getSchemaLoadSql())) {
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String schema = rs.getString("table_schema");
                    String table = rs.getString("table_name");
                    TableKey key = new TableKey(schema, table);
                    TableBuilder info = tables.computeIfAbsent(key, k -> new TableBuilder(k.schema(), k.table()));
                    String type = formatType(rs.getString("data_type"), rs.getString("udt_name"),
                            nullableInt(rs, "character_maximum_length"), nullableInt(rs, "numeric_precision"),
                            nullableInt(rs, "numeric_scale"));
                    boolean nullable = "YES".equalsIgnoreCase(rs.getString("is_nullable"));
                    info.columns.add(new ColumnBuilder(rs.getString("column_name"), type, nullable,
                            rs.getString("column_default")));
                }
            }
        }

        // 2. Clés primaires.
        try (PreparedStatement statement = prepare(connection, PRIMARY_KEYS_SQL)) {
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    primaryKeyColumns.add(rs.getString("table_schema") + "\u0000" + rs.getString("table_name")
                            + "\u0000" + rs.getString("column_name"));
                }
            }
        }
        for (TableBuilder table : tables.values()) {
            for (ColumnBuilder column : table.columns) {
                column.primaryKey = primaryKeyColumns.contains(
                        table.schema + "\u0000" + table.table + "\u0000" + column.name);
            }
        }

        // 3. Clés étrangères. pg_constraint + unnest(conkey, confkey) WITH ORDINALITY apparie
        // chaque colonne source à sa colonne cible à la même position, y compris pour les FK
        // composites ; constraint_column_usage perdait cet ordre et multipliait les lignes.
        try (PreparedStatement statement = prepare(connection, FOREIGN_KEYS_SQL)) {
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String schema = rs.getString("table_schema");
                    String table = rs.getString("table_name");
                    String name = rs.getString("constraint_name");
                    FkKey key = new FkKey(schema, table, name);
                    ForeignKeyBuilder fk = foreignKeys.computeIfAbsent(key, k -> new ForeignKeyBuilder(k.name()));
                    int position = rs.getInt("ordinal_position");
                    String sourceColumn = rs.getString("column_name");
                    fk.columns.putIfAbsent(position, sourceColumn);
                    fk.targetSchema = rs.getString("target_schema");
                    fk.targetTable = rs.getString("target_table");
                    String targetColumn = rs.getString("target_column");
                    if (targetColumn != null) {
                        fk.targetColumns.putIfAbsent(position, targetColumn);
                    }
                }
            }
        }

        // 4. Définitions d'index depuis pg_indexes.
        try (PreparedStatement statement = prepare(connection, INDEXES_SQL)) {
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    schemaIndexRow(rs.getString("schemaname"), rs.getString("tablename"), rs.getString("indexname"),
                            rs.getString("indexdef"), indexesByTable);
                }
            }
        }
        // 5. Attributs unique / valide depuis pg_index, fusionnés par schema.table.index.
        try (PreparedStatement statement = prepare(connection, INDEX_FLAGS_SQL)) {
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    IndexKey key = new IndexKey(rs.getString("schemaname"), rs.getString("tablename"),
                            rs.getString("indexname"));
                    indexFlags.put(key, new boolean[] { rs.getBoolean("indisunique"), rs.getBoolean("indisvalid") });
                }
            }
        }
        // Applique les attributs et rattache les index à leur table.
        for (Map.Entry<TableKey, List<IndexInfo>> entry : indexesByTable.entrySet()) {
            TableBuilder table = tables.get(entry.getKey());
            if (table == null) {
                continue; // vues matérialisées / tables étrangères : hors tables de base information_schema
            }
            for (IndexInfo raw : entry.getValue()) {
                boolean[] flags = indexFlags.getOrDefault(
                        new IndexKey(entry.getKey().schema(), entry.getKey().table(), raw.name()),
                        new boolean[] { raw.unique(), true });
                IndexInfo resolved = new IndexInfo(raw.name(), raw.definition(), flags[0], flags[1]);
                table.indexes.add(resolved);
            }
        }

        // 6. Rattache les clés étrangères et calcule le statut d'index pour TOUTES les tables
        //    (avant tout plafonnement ou filtrage).
        for (Map.Entry<FkKey, ForeignKeyBuilder> entry : foreignKeys.entrySet()) {
            FkKey key = entry.getKey();
            ForeignKeyBuilder fk = entry.getValue();
            TableBuilder table = tables.get(new TableKey(key.schema(), key.table()));
            if (table == null) {
                continue;
            }
            List<String> fkColumns = List.copyOf(fk.columns.values());
            fk.hasSupportingIndex = DbSchemaAnalyzer.supportsForeignKey(fkColumns, table.indexes);
            table.foreignKeys.add(fk);
        }

        List<SchemaSnapshot.Table> snapshotTables = new ArrayList<>(tables.size());
        for (TableBuilder table : tables.values()) {
            table.indexes.sort(Comparator.comparing(IndexInfo::name));
            table.foreignKeys.sort(Comparator.comparing(fk -> fk.name));
            List<SchemaSnapshot.Column> columns = table.columns.stream()
                    .map(c -> new SchemaSnapshot.Column(c.name, c.type, c.nullable, c.defaultValue, c.primaryKey))
                    .toList();
            List<SchemaSnapshot.Index> indexes = table.indexes.stream()
                    .map(i -> new SchemaSnapshot.Index(i.name(), i.definition(), i.unique(), i.valid()))
                    .toList();
            List<SchemaSnapshot.ForeignKey> fks = table.foreignKeys.stream()
                    .map(fk -> new SchemaSnapshot.ForeignKey(fk.name, List.copyOf(fk.columns.values()),
                            fk.targetSchema, fk.targetTable, List.copyOf(fk.targetColumns.values()),
                            fk.hasSupportingIndex))
                    .toList();
            snapshotTables.add(new SchemaSnapshot.Table(table.schema, table.table, columns, indexes, fks));
        }
        return new SchemaSnapshot(List.copyOf(snapshotTables));
    }

    private static void schemaIndexRow(String schema, String table, String index, String definition,
            Map<TableKey, List<IndexInfo>> indexesByTable) {
        TableKey tableKey = new TableKey(schema, table);
        boolean unique = definition != null && definition.toUpperCase(Locale.ROOT).startsWith("CREATE UNIQUE INDEX");
        indexesByTable.computeIfAbsent(tableKey, k -> new ArrayList<>())
                .add(new IndexInfo(index, definition, unique, true));
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.valueOf(value.toString());
    }

    /**
     * Formate un type PostgreSQL à partir des colonnes {@code information_schema.columns}
     * (type SQL standard, nom de type interne {@code udt_name}, longueur, précision, échelle).
     */
    private static String formatType(String dataType, String udtName, Integer charLength, Integer precision,
            Integer scale) {
        if (dataType == null || dataType.isBlank()) {
            return udtName == null ? "unknown" : udtName;
        }
        String type = dataType.toLowerCase(Locale.ROOT);
        return switch (type) {
            case "character varying" -> charLength == null ? "varchar" : "varchar(" + charLength + ")";
            case "character" -> charLength == null ? "char" : "char(" + charLength + ")";
            case "numeric" -> {
                if (precision == null) {
                    yield "numeric";
                }
                yield scale == null ? "numeric(" + precision + ")" : "numeric(" + precision + "," + scale + ")";
            }
            case "timestamp without time zone" -> "timestamp";
            case "timestamp with time zone" -> "timestamptz";
            case "time without time zone" -> "time";
            case "time with time zone" -> "timetz";
            case "array" -> udtName != null && udtName.startsWith("_") ? udtName.substring(1) + "[]" : "array";
            default -> type;
        };
    }
}
