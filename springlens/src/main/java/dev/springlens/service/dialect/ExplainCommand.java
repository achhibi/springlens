package dev.springlens.service.dialect;

import java.util.List;

/**
 * Statements needed to obtain an execution plan for an already validated read-only query.
 *
 * <p>Single-step dialects (PostgreSQL, MySQL, MariaDB) return the plan directly from
 * {@link #explainSql()} and leave {@link #fetchSql()} {@code null}. Two-step dialects (Oracle) first
 * execute {@link #explainSql()} (which fills {@code PLAN_TABLE}) and then read the plan with
 * {@link #fetchSql()} bound to {@link #fetchParameters()}. Both steps must run inside the same
 * transaction, which the caller always rolls back.</p>
 *
 * @param explainSql statement to execute first; returns the plan for single-step dialects
 * @param fetchSql query returning the plan for two-step dialects, or {@code null}
 * @param fetchParameters positional {@code PreparedStatement} parameters of {@link #fetchSql()}; never {@code null}
 * @param format output format, used to select the plan parser
 * @param analyzeApplied {@code true} if the plan contains actual execution statistics; {@code false} if
 *        only estimates are available (either requested, or not supported by the dialect)
 */
public record ExplainCommand(String explainSql, String fetchSql, List<String> fetchParameters, ExplainFormat format,
        boolean analyzeApplied) {

    /**
     * Canonical constructor: defensively copies the fetch parameters.
     *
     * @param explainSql statement to execute first
     * @param fetchSql query returning the plan, or {@code null}
     * @param fetchParameters positional parameters of {@code fetchSql}, possibly {@code null}
     * @param format output format
     * @param analyzeApplied whether actual execution statistics are produced
     */
    public ExplainCommand {
        fetchParameters = fetchParameters == null ? List.of() : List.copyOf(fetchParameters);
    }

    /**
     * Creates a single-step command.
     *
     * @param explainSql statement returning the plan
     * @param format output format
     * @param analyzeApplied whether actual execution statistics are produced
     * @return the command
     */
    public static ExplainCommand singleStep(String explainSql, ExplainFormat format, boolean analyzeApplied) {
        return new ExplainCommand(explainSql, null, List.of(), format, analyzeApplied);
    }

    /**
     * Indicates whether the plan must be read with a second query.
     *
     * @return {@code true} if {@link #fetchSql()} is not {@code null}
     */
    public boolean isTwoStep() {
        return fetchSql != null;
    }
}
