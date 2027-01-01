package dev.springlens.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import dev.springlens.service.schema.SchemaRenderer;
import dev.springlens.service.schema.SchemaSnapshot;
import dev.springlens.service.schema.SchemaSnapshotLoader;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implémente l'outil {@code inspect_db_schema}.
 *
 * <p>Le service se limite à l'orchestration : il nettoie le filtre, exécute le chargement des
 * métadonnées dans {@link ReadOnlyJdbcExecutor} (connexion dédiée, transaction lecture seule,
 * {@code rollback()} systématique) puis délègue le rendu JSON à {@link SchemaRenderer}.</p>
 *
 * <ul>
 *   <li>{@link SchemaSnapshotLoader} — cinq requêtes catalogues ({@code information_schema},
 *       {@code pg_indexes}, {@code pg_index}) et calcul du statut d'index des clés étrangères ;</li>
 *   <li>{@link SchemaRenderer} — filtrage Java (jamais concaténé au SQL), tri, plafonds et
 *       avertissements {@code MISSING_FK_INDEX}.</li>
 * </ul>
 */
@Service
public class DbSchemaService {

    /** Nombre maximal de tables détaillées retournées. @see SchemaRenderer#MAX_TABLES */
    public static final int MAX_TABLES = SchemaRenderer.MAX_TABLES;

    private final ReadOnlyJdbcExecutor jdbcExecutor;
    private final SchemaSnapshotLoader snapshotLoader;
    private final SchemaRenderer renderer;

    /**
     * Crée le service d'inspection de schéma.
     *
     * @param jdbcExecutor exécuteur JDBC strictement lecture seule
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse JSON
     */
    public DbSchemaService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper) {
        this(jdbcExecutor, jsonMapper, new SchemaSnapshotLoader(
                java.util.Objects.requireNonNullElseGet(jdbcExecutor.dialect(),
                        dev.springlens.service.dialect.PostgresDialect::new)));
    }

    /**
     * Creates the schema inspection service with a shared loader holding the 30 second snapshot cache.
     *
     * @param jdbcExecutor strictly read-only JDBC executor
     * @param jsonMapper Jackson mapper used to build the JSON response
     * @param snapshotLoader schema loader (shared with the index suggestion tool)
     */
    @Autowired
    public DbSchemaService(ReadOnlyJdbcExecutor jdbcExecutor, JsonMapper jsonMapper,
            SchemaSnapshotLoader snapshotLoader) {
        this.jdbcExecutor = jdbcExecutor;
        this.snapshotLoader = snapshotLoader;
        this.renderer = new SchemaRenderer(jsonMapper);
    }

    /**
     * Inspecte le schéma PostgreSQL configuré.
     *
     * @param tableFilter filtre optionnel insensible à la casse sur {@code table} ou
     *        {@code schema.table} ; {@code null} ou vide pour toutes les tables
     * @return la réponse JSON compacte (compteurs, tables, avertissements d'index manquant)
     * @throws dev.springlens.SpringLensException si la base n'est pas configurée, injoignable ou
     *         si une requête catalogue échoue
     */
    public ObjectNode inspect(String tableFilter) {
        String filter = tableFilter == null || tableFilter.isBlank() ? null : tableFilter.trim();
        SchemaSnapshot snapshot = snapshotLoader.loadCached(jdbcExecutor);
        return renderer.render(snapshot, filter);
    }
}
