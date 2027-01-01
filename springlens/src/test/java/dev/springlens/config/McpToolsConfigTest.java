package dev.springlens.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

import dev.springlens.SpringLensException;
import dev.springlens.service.ActuatorMetricsService;
import dev.springlens.service.BurstDebugService;
import dev.springlens.service.ContextInspectionService;
import dev.springlens.service.DbActivityService;
import dev.springlens.service.DbSchemaService;
import dev.springlens.service.DbStatsService;
import dev.springlens.service.EndpointDiagnosisService;
import dev.springlens.service.EndpointLogTraceService;
import dev.springlens.service.EndpointTraceService;
import dev.springlens.service.IndexSuggestionService;
import dev.springlens.service.LoggersInspectionService;
import dev.springlens.service.SetupDiagnosisService;
import dev.springlens.service.SqlExplainService;
import dev.springlens.service.ThreadDumpService;
import dev.springlens.service.TopQueriesService;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class McpToolsConfigTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ContextInspectionService contextInspectionService;
    private EndpointTraceService endpointTraceService;
    private SqlExplainService sqlExplainService;
    private DbSchemaService dbSchemaService;
    private BurstDebugService burstDebugService;
    private EndpointLogTraceService endpointLogTraceService;
    private SetupDiagnosisService setupDiagnosisService;
    private ActuatorMetricsService actuatorMetricsService;
    private ThreadDumpService threadDumpService;
    private LoggersInspectionService loggersInspectionService;
    private DbActivityService dbActivityService;
    private DbStatsService dbStatsService;
    private TopQueriesService topQueriesService;
    private EndpointDiagnosisService endpointDiagnosisService;
    private IndexSuggestionService indexSuggestionService;
    private Map<String, ToolCallback> callbacks;

    @BeforeEach
    void setUp() {
        contextInspectionService = mock(ContextInspectionService.class);
        endpointTraceService = mock(EndpointTraceService.class);
        sqlExplainService = mock(SqlExplainService.class);
        dbSchemaService = mock(DbSchemaService.class);
        burstDebugService = mock(BurstDebugService.class);
        endpointLogTraceService = mock(EndpointLogTraceService.class);
        setupDiagnosisService = mock(SetupDiagnosisService.class);
        actuatorMetricsService = mock(ActuatorMetricsService.class);
        threadDumpService = mock(ThreadDumpService.class);
        loggersInspectionService = mock(LoggersInspectionService.class);
        dbActivityService = mock(DbActivityService.class);
        dbStatsService = mock(DbStatsService.class);
        topQueriesService = mock(TopQueriesService.class);
        endpointDiagnosisService = mock(EndpointDiagnosisService.class);
        indexSuggestionService = mock(IndexSuggestionService.class);
        ToolCallbackProvider provider = new McpToolsConfig().springLensToolCallbackProvider(
                new ContextTools(contextInspectionService, jsonMapper),
                new TraceTools(endpointTraceService, jsonMapper),
                new ExplainTools(sqlExplainService, jsonMapper),
                new SchemaTools(dbSchemaService, jsonMapper),
                new BurstDebugTools(burstDebugService, jsonMapper),
                new EndpointLogTools(endpointLogTraceService, jsonMapper),
                new SetupTools(setupDiagnosisService, jsonMapper),
                new ActuatorMetricsTools(actuatorMetricsService, jsonMapper),
                new ThreadsTools(threadDumpService, jsonMapper),
                new LoggersTools(loggersInspectionService, jsonMapper),
                new DbActivityTools(dbActivityService, jsonMapper),
                new DbStatsTools(dbStatsService, jsonMapper),
                new TopQueriesTools(topQueriesService, jsonMapper),
                new EndpointDiagnosisTools(endpointDiagnosisService, jsonMapper),
                new IndexSuggestionTools(indexSuggestionService, jsonMapper));
        callbacks = Arrays.stream(provider.getToolCallbacks())
                .collect(Collectors.toMap(callback -> callback.getToolDefinition().name(), Function.identity()));
    }

    @Test
    void registersExactlyTheFifteenExpectedToolsWithDescriptionsAndSchemas() {
        assertThat(callbacks.keySet()).containsExactlyInAnyOrder(
                "inspect_spring_context", "trace_endpoint_sql", "explain_sql_query", "inspect_db_schema",
                "debug_burst", "trace_endpoint_logs", "diagnose_setup", "inspect_actuator_metrics",
                "inspect_threads", "inspect_loggers", "inspect_db_activity", "inspect_db_stats",
                "inspect_top_queries", "diagnose_endpoint", "suggest_indexes");
        for (ToolCallback callback : callbacks.values()) {
            assertThat(callback.getToolDefinition().description()).isNotBlank();
        }
        assertSchema("inspect_spring_context", "section", "filter");
        assertSchema("trace_endpoint_sql", "method", "path", "headersJson", "body");
        assertSchema("explain_sql_query", "sql", "analyze");
        assertSchema("debug_burst", "loggerName", "level", "method", "path", "headersJson");
        assertThat(callbacks.get("inspect_db_schema").getToolDefinition().inputSchema()).contains("tableFilter");
        assertSchema("trace_endpoint_logs", "method", "path", "headersJson", "body", "levelFilter", "loggerFilter",
                "includeStackTrace");
        assertSchema("inspect_actuator_metrics", "metric", "tagsJson");
        assertSchema("inspect_threads", "threadFilter", "onlyBlocked", "maxStackFrames");
        assertSchema("inspect_loggers", "filter", "onlyConfigured");
        assertSchema("inspect_db_activity", "minDurationMs", "includeIdleInTransaction", "maxRows");
        assertSchema("inspect_db_stats", "tableFilter", "includeUnusedIndexes");
        assertSchema("inspect_top_queries", "orderBy", "minCalls", "limit");
        assertSchema("diagnose_endpoint", "method", "path", "headersJson", "body", "includeSql", "includeLogs");
        assertSchema("suggest_indexes", "sql", "analyze");
        assertThat(callbacks.get("diagnose_setup").getToolDefinition().inputSchema()).isNotNull();
    }

    private void assertSchema(String toolName, String... expectedProperties) {
        String schema = callbacks.get(toolName).getToolDefinition().inputSchema();
        for (String property : expectedProperties) {
            assertThat(schema).as("tool %s schema", toolName).contains("\"" + property + "\"");
        }
    }

    @Test
    void routesToolCallsToServicesAndReturnsCompactJson() {
        ObjectNode result = jsonMapper.createObjectNode();
        result.put("section", "beans");
        result.put("count", 1);
        when(contextInspectionService.inspect("beans", "order")).thenReturn(result);

        String output = callbacks.get("inspect_spring_context")
                .call("{\"section\":\"beans\",\"filter\":\"order\"}");

        verify(contextInspectionService).inspect("beans", "order");
        assertThat(output).isEqualTo("{\"section\":\"beans\",\"count\":1}");
    }

    @Test
    void convertsServiceErrorsToErrorJsonAtTheToolBoundary() {
        when(sqlExplainService.explain("DELETE FROM orders", null))
                .thenThrow(new SpringLensException("ONLY_SELECT_ALLOWED", "Only SELECT is allowed.", "Use SELECT."));

        String output = callbacks.get("explain_sql_query").call("{\"sql\":\"DELETE FROM orders\"}");

        JsonNode node = jsonMapper.readTree(output);
        assertThat(node.get("error").asString()).isEqualTo("ONLY_SELECT_ALLOWED");
        assertThat(node.get("hint").asString()).isEqualTo("Use SELECT.");
    }

    @Test
    void schemaToolAcceptsCallWithoutArguments() {
        ObjectNode result = jsonMapper.createObjectNode();
        result.put("tables", 0);
        when(dbSchemaService.inspect(null)).thenReturn(result);

        String output = callbacks.get("inspect_db_schema").call("{}");

        verify(dbSchemaService).inspect(null);
        assertThat(output).isEqualTo("{\"tables\":0}");
    }

    @Test
    void setupToolAcceptsCallWithoutArguments() {
        ObjectNode result = jsonMapper.createObjectNode();
        result.put("status", "OK");
        when(setupDiagnosisService.diagnose()).thenReturn(result);

        String output = callbacks.get("diagnose_setup").call("{}");

        verify(setupDiagnosisService).diagnose();
        assertThat(output).isEqualTo("{\"status\":\"OK\"}");
    }

    @Test
    void threadsToolParsesIntegerAndBooleanArguments() {
        ObjectNode result = jsonMapper.createObjectNode();
        result.put("totalThreads", 3);
        when(threadDumpService.inspect("http", true, 5)).thenReturn(result);

        String output = callbacks.get("inspect_threads")
                .call("{\"threadFilter\":\"http\",\"onlyBlocked\":true,\"maxStackFrames\":5}");

        verify(threadDumpService).inspect("http", true, 5);
        assertThat(output).isEqualTo("{\"totalThreads\":3}");
    }
}
