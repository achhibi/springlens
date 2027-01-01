package dev.springlens.config;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import dev.springlens.tools.ActuatorMetricsTools;
import dev.springlens.tools.BurstDebugTools;
import dev.springlens.tools.ContextTools;
import dev.springlens.tools.DbActivityTools;
import dev.springlens.tools.DbStatsTools;
import dev.springlens.tools.EndpointDiagnosisTools;
import dev.springlens.tools.EndpointLogTools;
import dev.springlens.tools.ExplainTools;
import dev.springlens.tools.IndexSuggestionTools;
import dev.springlens.tools.LoggersTools;
import dev.springlens.tools.SchemaTools;
import dev.springlens.tools.SetupTools;
import dev.springlens.tools.ThreadsTools;
import dev.springlens.tools.TopQueriesTools;
import dev.springlens.tools.TraceTools;

/**
 * Exposes the fifteen {@code @Tool} objects as MCP tools. Spring AI auto-configuration collects
 * each {@link ToolCallbackProvider} bean and converts its callbacks to MCP tool specifications.
 */
@Configuration
public class McpToolsConfig {

    /**
     * Creates the MCP configuration (the tool provider is declared by the {@code @Bean} method).
     */
    public McpToolsConfig() {
    }

    /**
     * Declares the provider for the fifteen SpringLens MCP tools.
     *
     * @param contextTools tool {@code inspect_spring_context}
     * @param traceTools tool {@code trace_endpoint_sql}
     * @param explainTools tool {@code explain_sql_query}
     * @param schemaTools tool {@code inspect_db_schema}
     * @param burstDebugTools tool {@code debug_burst}
     * @param endpointLogTools tool {@code trace_endpoint_logs}
     * @param setupTools tool {@code diagnose_setup}
     * @param actuatorMetricsTools tool {@code inspect_actuator_metrics}
     * @param threadsTools tool {@code inspect_threads}
     * @param loggersTools tool {@code inspect_loggers}
     * @param dbActivityTools tool {@code inspect_db_activity}
     * @param dbStatsTools tool {@code inspect_db_stats}
     * @param topQueriesTools tool {@code inspect_top_queries}
     * @param endpointDiagnosisTools tool {@code diagnose_endpoint}
     * @param indexSuggestionTools tool {@code suggest_indexes}
     * @return the MCP callback provider
     */
    @Bean
    public ToolCallbackProvider springLensToolCallbackProvider(ContextTools contextTools, TraceTools traceTools,
            ExplainTools explainTools, SchemaTools schemaTools, BurstDebugTools burstDebugTools,
            EndpointLogTools endpointLogTools, SetupTools setupTools, ActuatorMetricsTools actuatorMetricsTools,
            ThreadsTools threadsTools, LoggersTools loggersTools, DbActivityTools dbActivityTools,
            DbStatsTools dbStatsTools, TopQueriesTools topQueriesTools, EndpointDiagnosisTools endpointDiagnosisTools,
            IndexSuggestionTools indexSuggestionTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(contextTools, traceTools, explainTools, schemaTools, burstDebugTools, endpointLogTools,
                        setupTools, actuatorMetricsTools, threadsTools, loggersTools, dbActivityTools, dbStatsTools,
                        topQueriesTools, endpointDiagnosisTools, indexSuggestionTools)
                .build();
    }
}
