package dev.springlens.service.dialect;

/**
 * Output format produced by a dialect's {@code EXPLAIN} command; selects the plan parser to use.
 */
public enum ExplainFormat {

    /** PostgreSQL {@code EXPLAIN (FORMAT JSON)}: a JSON array whose first element holds {@code Plan}. */
    POSTGRES_JSON,

    /** MySQL 8+ {@code EXPLAIN FORMAT=JSON}: a JSON document rooted at {@code query_block} (estimates only). */
    MYSQL_JSON,

    /** MySQL 8.0.18+ {@code EXPLAIN ANALYZE}: an indented text tree with {@code actual time=... rows=... loops=...}. */
    MYSQL_TREE,

    /** MariaDB {@code EXPLAIN FORMAT=JSON} / {@code ANALYZE FORMAT=JSON}: JSON rooted at {@code query_block}. */
    MARIADB_JSON,

    /** Oracle {@code DBMS_XPLAN.DISPLAY} text output (one {@code PLAN_TABLE_OUTPUT} line per row). */
    ORACLE_XPLAN_TEXT
}
