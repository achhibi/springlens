package dev.springlens.service.schema;

import java.util.List;

/**
 * Instantané immuable du schéma PostgreSQL d'une base, chargé par
 * {@link SchemaSnapshotLoader} puis rendu en JSON par {@link SchemaRenderer}.
 *
 * <p>Les tables sont conservées dans l'ordre de découverte ; le tri et le filtrage sont la
 * responsabilité du rendu. Toutes les listes sont immuables.</p>
 *
 * @param tables tables de base (hors schémas système), dans l'ordre de chargement
 */
public record SchemaSnapshot(List<Table> tables) {

    /**
     * Table de base et ses métadonnées.
     *
     * @param schema schéma PostgreSQL
     * @param name nom de la table
     * @param columns colonnes dans l'ordre ordinal
     * @param indexes index de la table, triés par nom
     * @param foreignKeys clés étrangères de la table, triées par nom
     */
    public record Table(String schema, String name, List<Column> columns, List<Index> indexes,
            List<ForeignKey> foreignKeys) {
    }

    /**
     * Colonne d'une table.
     *
     * @param name nom de la colonne
     * @param type type PostgreSQL formaté (par exemple {@code varchar(20)}, {@code timestamptz})
     * @param nullable {@code true} si la colonne accepte {@code NULL}
     * @param defaultValue expression par défaut, ou {@code null}
     * @param primaryKey {@code true} si la colonne appartient à la clé primaire
     */
    public record Column(String name, String type, boolean nullable, String defaultValue, boolean primaryKey) {
    }

    /**
     * Index PostgreSQL avec ses attributs résolus depuis {@code pg_index}.
     *
     * @param name nom de l'index
     * @param definition définition {@code pg_indexes.indexdef}
     * @param unique {@code true} si l'index est unique
     * @param valid {@code true} si l'index est valide ({@code indisvalid})
     */
    public record Index(String name, String definition, boolean unique, boolean valid) {
    }

    /**
     * Clé étrangère d'une table.
     *
     * @param name nom de la contrainte
     * @param columns colonnes sources, ordonnées par position dans la contrainte
     * @param targetSchema schéma de la table référencée
     * @param targetTable table référencée
     * @param targetColumns colonnes référencées (ensemble trié, sans doublon)
     * @param hasSupportingIndex {@code true} si un index valide et non partiel couvre les
     *        colonnes sources en tête
     */
    public record ForeignKey(String name, List<String> columns, String targetSchema, String targetTable,
            List<String> targetColumns, boolean hasSupportingIndex) {
    }
}
