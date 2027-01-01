package dev.springlens.service;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.security.ReadOnlySqlValidator;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.ExplainCommand;
import dev.springlens.service.dialect.ExplainFormat;
import dev.springlens.service.dialect.PostgresDialect;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Implements the {@code explain_sql_query} tool.
 *
 * <p>The SQL is first validated as read-only by {@link ReadOnlySqlValidator}, then wrapped by the active
 * {@link DatabaseDialect} into its explain command and run inside {@link ReadOnlyJdbcExecutor} (dedicated
 * connection, read-only transaction, unconditional {@code rollback()}, query timeout). The statement is always
 * a {@link PreparedStatement}: with PgJDBC this forces the extended query protocol, which rejects
 * multi-statement text on the server side as a second line of defence. All result rows are read, as Oracle
 * {@code DBMS_XPLAN} and MySQL {@code FORMAT=TREE} return one row per plan line. PostgreSQL JSON plans are
 * summarized by {@link ExplainPlanSynthesizer}; other dialects return the plan text.</p>
 */
@Service
public class SqlExplainService {

    /** Defensive cap on the number of plan rows read. */
    static final int MAX_PLAN_ROWS = 2_000;

    private static final int FETCH_SIZE = 200;

    private final ReadOnlyJdbcExecutor jdbcExecutor;
    private final ExplainPlanSynthesizer synthesizer;
    private final JsonMapper jsonMapper;
    private final DatabaseDialect dialect;

    /**
     * Creates the query explanation service.
     *
     * @param jdbcExecutor strictly read-only JDBC executor
     * @param synthesizer PostgreSQL plan synthesizer
     * @param jsonMapper Jackson mapper used to parse JSON plans
     * @param dialect active database dialect
     */
    @Autowired
    public SqlExplainService(ReadOnlyJdbcExecutor jdbcExecutor, ExplainPlanSynthesizer synthesizer,
            JsonMapper jsonMapper, DatabaseDialect dialect) {
        this.jdbcExecutor = jdbcExecutor;
        this.synthesizer = synthesizer;
        this.jsonMapper = jsonMapper;
        this.dialect = dialect;
    }

    /**
     * Creates the service using the dialect of the executor (PostgreSQL if it has none).
     *
     * @param jdbcExecutor strictly read-only JDBC executor
     * @param synthesizer PostgreSQL plan synthesizer
     * @param jsonMapper Jackson mapper used to parse JSON plans
     */
    public SqlExplainService(ReadOnlyJdbcExecutor jdbcExecutor, ExplainPlanSynthesizer synthesizer,
            JsonMapper jsonMapper) {
        this(jdbcExecutor, synthesizer, jsonMapper,
                Objects.requireNonNullElseGet(jdbcExecutor.dialect(), PostgresDialect::new));
    }

    /**
     * Explains a read-only query.
     *
     * @param sql {@code SELECT} or {@code WITH ... SELECT} query
     * @param analyze {@code true} to really execute the query in the read-only transaction and get measured
     *        statistics; {@code false} or {@code null} for an estimate without execution
     * @return the JSON plan summary, with the normalized {@code sql} field
     * @throws SpringLensException if the SQL is refused, the database is not configured or reachable, or
     *         the explain step fails
     */
    public ObjectNode explain(String sql, Boolean analyze) {
        String cleanedSql = ReadOnlySqlValidator.validateAndClean(sql);
        boolean useAnalyze = Boolean.TRUE.equals(analyze);
        ExplainCommand command = dialect.explainCommand(cleanedSql, useAnalyze);

        List<String> rows = jdbcExecutor.execute(connection -> readPlanRows(connection, command));

        ObjectNode out;
        if (command.format() == ExplainFormat.POSTGRES_JSON) {
            out = synthesizer.synthesize(parseJson(rows.get(0)), useAnalyze);
        }
        else {
            out = jsonMapper.createObjectNode();
            out.put("dialect", dialect.getName());
            out.put("format", command.format().name());
            out.put("analyze", command.analyzeApplied());
            out.put("planText", String.join("\n", rows));
        }
        out.put("sql", SqlNormalizer.normalize(cleanedSql));
        return out;
    }

    private List<String> readPlanRows(java.sql.Connection connection, ExplainCommand command) throws SQLException {
        if (command.isTwoStep()) {
            // Oracle: EXPLAIN PLAN fills PLAN_TABLE (rolled back later), then DBMS_XPLAN reads it back.
            try (PreparedStatement explain = connection.prepareStatement(command.explainSql())) {
                explain.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
                explain.execute();
            }
            try (PreparedStatement fetch = connection.prepareStatement(command.fetchSql())) {
                fetch.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
                fetch.setFetchSize(FETCH_SIZE);
                fetch.setMaxRows(MAX_PLAN_ROWS);
                List<String> params = command.fetchParameters();
                for (int i = 0; i < params.size(); i++) {
                    fetch.setString(i + 1, params.get(i));
                }
                try (ResultSet rs = fetch.executeQuery()) {
                    return collect(rs);
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(command.explainSql())) {
            statement.setQueryTimeout(ReadOnlyJdbcExecutor.QUERY_TIMEOUT_SECONDS);
            statement.setFetchSize(FETCH_SIZE);
            statement.setMaxRows(MAX_PLAN_ROWS);
            try (ResultSet rs = statement.executeQuery()) {
                return collect(rs);
            }
        }
    }

    private static List<String> collect(ResultSet rs) throws SQLException {
        List<String> rows = new ArrayList<>();
        while (rs.next()) {
            String value = rs.getString(1);
            if (value != null) {
                rows.add(value);
            }
        }
        if (rows.isEmpty()) {
            throw new SpringLensException(ErrorCodes.EXPLAIN_NO_RESULT,
                    "EXPLAIN returned no rows for this query.",
                    "Make sure the query is a valid SELECT statement for the configured database.");
        }
        if (rows.stream().allMatch(String::isBlank)) {
            throw new SpringLensException(ErrorCodes.INVALID_EXPLAIN_OUTPUT, "EXPLAIN returned an empty plan.");
        }
        return rows;
    }

    private JsonNode parseJson(String json) {
        if (json == null || json.isBlank()) {
            throw new SpringLensException(ErrorCodes.INVALID_EXPLAIN_OUTPUT, "EXPLAIN returned an empty plan.");
        }
        try {
            return jsonMapper.readTree(json);
        }
        catch (JacksonException ex) {
            throw new SpringLensException(ErrorCodes.INVALID_EXPLAIN_OUTPUT,
                    "EXPLAIN output could not be parsed as JSON.");
        }
    }
}
