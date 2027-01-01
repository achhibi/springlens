package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.context.ConditionsProjector;
import dev.springlens.service.context.EnvProjector;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class ContextInspectionServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private ActuatorClient actuatorClient;
    private ContextInspectionService service;

    @BeforeEach
    void setUp() {
        actuatorClient = mock(ActuatorClient.class);
        service = new ContextInspectionService(actuatorClient, jsonMapper);
    }

    private static void assertCode(String expectedCode, ThrowingRunnable action) {
        SpringLensException ex = catchThrowableOfType(action::run, SpringLensException.class);
        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(expectedCode);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    // ------------------------------------------------------------------ beans

    @Test
    void projectsFiltersAndSortsBeansCaseInsensitively() {
        when(actuatorClient.getJson("/beans")).thenReturn(jsonMapper.readTree("""
                {"contexts":{"application":{"beans":{
                  "orderService":{"type":"com.example.OrderService","scope":"singleton","resource":"file [app.jar]",
                    "aliases":["svc"],"dependencies":["orderRepository","clock"]},
                  "orderRepository":{"type":"com.example.OrderRepository","scope":"singleton",
                    "dependencies":["entityManagerFactory"]},
                  "paymentGateway":{"type":"com.example.PaymentService","scope":"prototype"}
                }}}}
                """));

        ObjectNode all = service.inspect("beans", null);
        assertThat(all.get("section").asString()).isEqualTo("beans");
        assertThat(all.has("filter")).isFalse();
        assertThat(all.get("count").asInt()).isEqualTo(3);
        assertThat(all.get("totalCount").asInt()).isEqualTo(3);
        assertThat(all.get("matchedCount").asInt()).isEqualTo(3);
        assertThat(all.get("truncated").asBoolean()).isFalse();
        JsonNode beans = all.get("beans");
        assertThat(beans.size()).isEqualTo(3);
        assertThat(beans.get(0).get("name").asString()).isEqualTo("orderRepository");
        assertThat(beans.get(1).get("name").asString()).isEqualTo("orderService");
        assertThat(beans.get(1).get("type").asString()).isEqualTo("com.example.OrderService");
        assertThat(beans.get(1).get("scope").asString()).isEqualTo("singleton");
        assertThat(beans.get(1).get("resource").asString()).isEqualTo("file [app.jar]");
        assertThat(beans.get(1).get("aliases").get(0).asString()).isEqualTo("svc");
        assertThat(beans.get(1).get("dependencies").toString()).contains("clock", "orderRepository");
        assertThat(beans.get(2).get("name").asString()).isEqualTo("paymentGateway");

        ObjectNode filtered = service.inspect("beans", "ORDER");
        assertThat(filtered.get("filter").asString()).isEqualTo("ORDER");
        assertThat(filtered.get("totalCount").asInt()).isEqualTo(3);
        assertThat(filtered.get("matchedCount").asInt()).isEqualTo(2);
        assertThat(filtered.get("beans").toString()).doesNotContain("paymentGateway");

        // Filter also matches aliases/dependencies/types, not just bean names.
        ObjectNode byDependency = service.inspect("beans", "cLoCk");
        assertThat(byDependency.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(byDependency.get("beans").get(0).get("name").asString()).isEqualTo("orderService");

        ObjectNode byType = service.inspect("beans", "paymentservice");
        assertThat(byType.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(byType.get("beans").get(0).get("name").asString()).isEqualTo("paymentGateway");

        ObjectNode none = service.inspect("beans", "does-not-exist");
        assertThat(none.get("matchedCount").asInt()).isZero();
        assertThat(none.get("beans").size()).isZero();
    }

    @Test
    void capsBeansAtThreeHundred() {
        ObjectNode root = jsonMapper.createObjectNode();
        ObjectNode beans = root.putObject("contexts").putObject("application").putObject("beans");
        for (int i = 0; i < 305; i++) {
            ObjectNode bean = beans.putObject(String.format("bean%03d", i));
            bean.put("type", "com.example.Bean");
            bean.put("scope", "singleton");
        }
        when(actuatorClient.getJson("/beans")).thenReturn(root);

        ObjectNode out = service.inspect("beans", null);

        assertThat(out.get("count").asInt()).isEqualTo(300);
        assertThat(out.get("beans").size()).isEqualTo(300);
        assertThat(out.get("totalCount").asInt()).isEqualTo(305);
        assertThat(out.get("matchedCount").asInt()).isEqualTo(305);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    // ------------------------------------------------------------- conditions

    @Test
    void projectsPositiveAndNegativeConditionsWithExactReasons() {
        when(actuatorClient.getJson("/conditions")).thenReturn(jsonMapper.readTree("""
                {"contexts":{"application":{
                  "positiveMatches":{
                    "DataSourceAutoConfiguration#dataSource":[
                      {"condition":"OnClassCondition","message":"@ConditionalOnClass found required class 'javax.sql.DataSource'"},
                      {"condition":"OnPropertyCondition","message":"@ConditionalOnProperty (spring.datasource.url) matched"}
                    ]
                  },
                  "negativeMatches":{
                    "FlywayAutoConfiguration":{
                      "notMatched":[{"condition":"OnClassCondition","message":"@ConditionalOnClass did not find required class 'org.flywaydb.core.Flyway'"}],
                      "matched":[{"condition":"OnBeanCondition","message":"matched something"}]
                    },
                    "RedisAutoConfiguration":{
                      "notMatched":[],
                      "matched":[{"condition":"OnClassCondition","message":"@ConditionalOnClass did not find required class 'io.lettuce.core.RedisClient'"}]
                    }
                  }
                }}}
                """));

        ObjectNode out = service.inspect("conditions", null);

        assertThat(out.get("section").asString()).isEqualTo("conditions");
        assertThat(out.get("counts").get("positive").asInt()).isEqualTo(2);
        assertThat(out.get("counts").get("negative").asInt()).isEqualTo(2);
        assertThat(out.get("returned").get("positive").asInt()).isEqualTo(2);
        assertThat(out.get("returned").get("negative").asInt()).isEqualTo(2);
        assertThat(out.get("truncated").asBoolean()).isFalse();

        JsonNode positive = out.get("positiveMatches");
        assertThat(positive.size()).isEqualTo(2);
        assertThat(positive.get(0).get("source").asString()).isEqualTo("DataSourceAutoConfiguration#dataSource");
        assertThat(positive.get(0).get("condition").asString()).isEqualTo("OnClassCondition");
        assertThat(positive.get(0).get("message").asString())
                .isEqualTo("@ConditionalOnClass found required class 'javax.sql.DataSource'");
        assertThat(positive.get(1).get("condition").asString()).isEqualTo("OnPropertyCondition");
        assertThat(positive.get(1).get("message").asString())
                .isEqualTo("@ConditionalOnProperty (spring.datasource.url) matched");

        JsonNode negative = out.get("negativeMatches");
        assertThat(negative.size()).isEqualTo(2);
        assertThat(negative.get(0).get("source").asString()).isEqualTo("FlywayAutoConfiguration");
        assertThat(negative.get(0).get("message").asString())
                .isEqualTo("@ConditionalOnClass did not find required class 'org.flywaydb.core.Flyway'");
        assertThat(negative.toString()).doesNotContain("matched something");
        assertThat(negative.get(1).get("source").asString()).isEqualTo("RedisAutoConfiguration");
        assertThat(negative.get(1).get("message").asString())
                .isEqualTo("@ConditionalOnClass did not find required class 'io.lettuce.core.RedisClient'");

        ObjectNode filtered = service.inspect("conditions", "FLYWAY");
        assertThat(filtered.get("counts").get("positive").asInt()).isZero();
        assertThat(filtered.get("counts").get("negative").asInt()).isEqualTo(1);
        assertThat(filtered.get("negativeMatches").get(0).get("source").asString()).isEqualTo("FlywayAutoConfiguration");

        ObjectNode byMessage = service.inspect("conditions", "did not find required class");
        assertThat(byMessage.get("counts").get("positive").asInt()).isZero();
        assertThat(byMessage.get("counts").get("negative").asInt()).isEqualTo(2);
    }

    @Test
    void filtersConditionsOnTheFullMessageBeforeTruncatingTheDisplayedMessage() {
        String longMessage = "x".repeat(ConditionsProjector.MAX_DESCRIPTION_CHARS + 5) + " needle-at-end";
        when(actuatorClient.getJson("/conditions")).thenReturn(jsonMapper.readTree("""
                {"contexts":{"application":{"positiveMatches":{"BigAutoConfiguration":[
                  {"condition":"OnClassCondition","message":"%s"}
                ]}}}}
                """.formatted(longMessage)));

        ObjectNode out = service.inspect("conditions", "needle-at-end");

        assertThat(out.get("counts").get("positive").asInt()).isEqualTo(1);
        assertThat(out.get("positiveMatches").size()).isEqualTo(1);
        assertThat(out.get("positiveMatches").get(0).get("message").asString())
                .hasSize(ConditionsProjector.MAX_DESCRIPTION_CHARS + 3)
                .endsWith("...");
    }

    @Test
    void capsConditionsAtOneHundredPerSideAndFlagsTruncation() {
        ObjectNode root = jsonMapper.createObjectNode();
        ObjectNode ctx = root.putObject("contexts").putObject("application");
        var positive = ctx.putObject("positiveMatches").putArray("BigAutoConfiguration");
        for (int i = 0; i < 105; i++) {
            positive.addObject().put("condition", "OnClassCondition").put("message", "condition " + i);
        }
        var negative = ctx.putObject("negativeMatches").putObject("BigNegative").putArray("notMatched");
        for (int i = 0; i < 103; i++) {
            negative.addObject().put("condition", "OnMissingBeanCondition").put("message", "missing " + i);
        }
        when(actuatorClient.getJson("/conditions")).thenReturn(root);

        ObjectNode out = service.inspect("conditions", null);

        assertThat(out.get("counts").get("positive").asInt()).isEqualTo(105);
        assertThat(out.get("counts").get("negative").asInt()).isEqualTo(103);
        assertThat(out.get("returned").get("positive").asInt()).isEqualTo(100);
        assertThat(out.get("returned").get("negative").asInt()).isEqualTo(100);
        assertThat(out.get("positiveMatches").size()).isEqualTo(100);
        assertThat(out.get("negativeMatches").size()).isEqualTo(100);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    // --------------------------------------------------------------- mappings

    @Test
    void projectsAndFiltersMappingsWithPredicateFallback() {
        when(actuatorClient.getJson("/mappings")).thenReturn(jsonMapper.readTree("""
                {"contexts":{"application":{"mappings":{"dispatcherServlets":{"dispatcherServlet":[
                  {"handler":"com.example.OrderController#getOrder(Long)","predicate":"GET /api/orders/{id}",
                   "details":{"handlerMethod":{"className":"com.example.OrderController","name":"getOrder","descriptor":"(Long)"},
                     "requestMappingConditions":{"patterns":["/api/orders/{id}"],"methods":["GET"]}}},
                  {"handler":"com.example.OrderController#create(Object)","predicate":"POST /api/orders",
                   "details":{"handlerMethod":{"className":"com.example.OrderController","name":"create","descriptor":"(Object)"},
                     "requestMappingConditions":{"patterns":["/api/orders"],"methods":["POST"]}}},
                  {"handler":"com.example.LegacyController#legacy()","predicate":"{GET /legacy}","details":{}},
                  {"handler":"com.example.PaymentController#pay()","predicate":"POST /api/payments",
                   "details":{"handlerMethod":{"className":"com.example.PaymentController","name":"pay","descriptor":"()"},
                     "requestMappingConditions":{"patterns":["/api/payments"],"methods":["POST"]}}}
                ]}}}}}
                """));

        ObjectNode all = service.inspect("mappings", null);
        assertThat(all.get("section").asString()).isEqualTo("mappings");
        assertThat(all.get("totalCount").asInt()).isEqualTo(4);
        assertThat(all.get("matchedCount").asInt()).isEqualTo(4);
        assertThat(all.get("count").asInt()).isEqualTo(4);
        assertThat(all.get("truncated").asBoolean()).isFalse();

        ObjectNode orders = service.inspect("mappings", "ORDERS");
        assertThat(orders.get("matchedCount").asInt()).isEqualTo(2);
        JsonNode mappings = orders.get("mappings");
        assertThat(mappings.size()).isEqualTo(2);
        assertThat(mappings.get(0).get("patterns").get(0).asString()).isEqualTo("/api/orders");
        assertThat(mappings.get(0).get("methods").toString()).contains("POST");
        assertThat(mappings.get(0).get("handlerClass").asString()).isEqualTo("com.example.OrderController");
        assertThat(mappings.get(0).get("handler").asString()).contains("create");
        assertThat(mappings.get(1).get("patterns").get(0).asString()).isEqualTo("/api/orders/{id}");
        assertThat(mappings.get(1).get("methods").toString()).contains("GET");
        assertThat(mappings.get(1).get("handler").asString()).contains("getOrder");
        assertThat(orders.toString()).doesNotContain("PaymentController");

        ObjectNode legacy = service.inspect("mappings", "legacy");
        assertThat(legacy.get("matchedCount").asInt()).isEqualTo(1);
        JsonNode legacyEntry = legacy.get("mappings").get(0);
        assertThat(legacyEntry.get("patterns").get(0).asString()).isEqualTo("/legacy");
        assertThat(legacyEntry.get("methods").get(0).asString()).isEqualTo("GET");
        assertThat(legacyEntry.get("handler").asString()).isEqualTo("com.example.LegacyController#legacy()");
        assertThat(legacyEntry.has("handlerClass")).isFalse();

        ObjectNode byMethod = service.inspect("mappings", "post");
        assertThat(byMethod.get("matchedCount").asInt()).isEqualTo(2);
    }

    // -------------------------------------------------------------------- env

    @Test
    void masksEnvSecretsBeforeProjectionAndBeforeFiltering() {
        when(actuatorClient.getJson("/env")).thenReturn(jsonMapper.readTree("""
                {
                  "activeProfiles":["local"],
                  "defaultProfiles":["default"],
                  "propertySources":[
                    {"name":"systemEnvironment","properties":{
                      "SPRING_DATASOURCE_PASSWORD":{"value":"hunter2","origin":"System Environment Property \\"SPRING_DATASOURCE_PASSWORD\\""},
                      "SERVER_PORT":{"value":8080,"origin":"System Environment"}
                    }},
                    {"name":"applicationConfig: [classpath:/application-local.yml]","properties":{
                      "spring.datasource.url":{"value":"jdbc:postgresql://localhost:5432/app","origin":"classpath:/application-local.yml"},
                      "spring.datasource.password":{"value":"s3cr3t","origin":"classpath:/application-local.yml"},
                      "security.jwt.secret":{"value":{"nested":"token-value"},"origin":"classpath:/application-local.yml"},
                      "app.name":{"value":"orders-api","origin":"classpath:/application-local.yml"},
                      "app.flag":{"value":true,"origin":"classpath:/application-local.yml"},
                      "app.nulls":{"value":null,"origin":"classpath:/application-local.yml"}
                    }}
                  ]
                }
                """));

        ObjectNode all = service.inspect("env", null);
        assertThat(all.get("section").asString()).isEqualTo("env");
        assertThat(all.get("activeProfiles").toString()).contains("local");
        assertThat(all.get("defaultProfiles").toString()).contains("default");
        assertThat(all.get("totalCount").asInt()).isEqualTo(8);
        assertThat(all.get("matchedCount").asInt()).isEqualTo(8);
        assertThat(all.get("count").asInt()).isEqualTo(8);
        assertThat(all.get("truncated").asBoolean()).isFalse();

        String raw = all.toString();
        assertThat(raw).doesNotContain("hunter2", "s3cr3t", "token-value");
        assertThat(raw).contains("jdbc:postgresql://localhost:5432/app", "orders-api", "8080");
        JsonNode properties = all.get("properties");
        JsonNode password = null;
        JsonNode port = null;
        JsonNode flag = null;
        JsonNode nullValue = null;
        for (JsonNode property : properties) {
            switch (property.get("key").asString()) {
                case "spring.datasource.password" -> password = property;
                case "SERVER_PORT" -> port = property;
                case "app.flag" -> flag = property;
                case "app.nulls" -> nullValue = property;
                default -> {
                }
            }
        }
        assertThat(password).isNotNull();
        assertThat(password.get("value").asString()).isEqualTo(SecretMasker.MASK);
        assertThat(port.get("value").asInt()).isEqualTo(8080);
        assertThat(flag.get("value").asBoolean()).isTrue();
        assertThat(nullValue.get("value").isNull()).isTrue();

        ObjectNode datasource = service.inspect("env", "datasource");
        assertThat(datasource.get("totalCount").asInt()).isEqualTo(8);
        assertThat(datasource.get("matchedCount").asInt()).isEqualTo(3);
        assertThat(datasource.get("properties").toString())
                .doesNotContain("hunter2", "s3cr3t")
                .contains("jdbc:postgresql://localhost:5432/app");

        // A filter matching only the secret value must not reveal that it exists
        // (the filter itself is echoed back, but no property may match it).
        ObjectNode bySecret = service.inspect("env", "hunter2");
        assertThat(bySecret.get("matchedCount").asInt()).isZero();
        assertThat(bySecret.get("properties").size()).isZero();
        assertThat(bySecret.get("properties").toString()).doesNotContain("hunter2");

        ObjectNode byOrigin = service.inspect("env", "application-local.yml");
        assertThat(byOrigin.get("matchedCount").asInt()).isEqualTo(6);
    }

    @Test
    void envProjectorMasksTextValuesOriginAndSourceBeforeFiltering() {
        JsonNode root = jsonMapper.readTree("""
                {
                  "propertySources":[
                    {"name":"config https://user:sourcepass@example.test/app.yml","properties":{
                      "app.note":{"value":"token=value-secret","origin":"https://user:originpass@example.test/a.yml"},
                      "app.plain":{"value":"visible","origin":"classpath:/application.yml"}
                    }}
                  ]
                }
                """);
        EnvProjector projector = new EnvProjector(jsonMapper);

        ObjectNode all = projector.project(root, null);

        assertThat(all.toString())
                .doesNotContain("sourcepass", "originpass", "value-secret")
                .contains("***MASKED***", "visible");
        assertThat(projector.project(root, "value-secret").get("matchedCount").asInt()).isZero();
        assertThat(projector.project(root, "originpass").get("matchedCount").asInt()).isZero();
        assertThat(projector.project(root, "sourcepass").get("matchedCount").asInt()).isZero();
        assertThat(projector.project(root, "app.note").get("matchedCount").asInt()).isEqualTo(1);
    }

    // ----------------------------------------------------------------- flyway

    @Test
    void projectsFlywayMigrationsCountsFailedAndAppliesFilter() {
        when(actuatorClient.getJson("/flyway")).thenReturn(jsonMapper.readTree("""
                {"contexts":{"application":{"flywayBeans":{"flyway":{"migrations":[
                  {"version":"1","description":"create orders","script":"V1__create_orders.sql","type":"SQL",
                   "state":"SUCCESS","installedBy":"app","installedOn":"2026-01-01T10:00:00Z","executionTime":12,"installedRank":1},
                  {"version":"2","description":"add index","script":"V2__add_index.sql","type":"SQL",
                   "state":"FAILED","installedBy":"app","installedOn":"2026-01-02T10:00:00Z","executionTime":3,"installedRank":2},
                  {"description":"seed","script":"R__seed.sql","type":"SQL","state":"SUCCESS"}
                ]}}}}}
                """));

        ObjectNode all = service.inspect("flyway", null);
        assertThat(all.get("section").asString()).isEqualTo("flyway");
        assertThat(all.get("counts").get("migrations").asInt()).isEqualTo(3);
        assertThat(all.get("counts").get("failed").asInt()).isEqualTo(1);
        assertThat(all.get("matchedCount").asInt()).isEqualTo(3);
        assertThat(all.get("count").asInt()).isEqualTo(3);
        assertThat(all.get("truncated").asBoolean()).isFalse();
        JsonNode migrations = all.get("migrations");
        assertThat(migrations.size()).isEqualTo(3);
        assertThat(migrations.get(0).get("version").asString()).isEqualTo("1");
        assertThat(migrations.get(0).get("state").asString()).isEqualTo("SUCCESS");
        assertThat(migrations.get(0).get("executionTime").asInt()).isEqualTo(12);
        assertThat(migrations.get(1).get("state").asString()).isEqualTo("FAILED");
        assertThat(migrations.get(1).get("installedRank").asInt()).isEqualTo(2);
        assertThat(migrations.get(2).has("version")).isFalse();
        assertThat(migrations.get(2).get("script").asString()).isEqualTo("R__seed.sql");

        ObjectNode index = service.inspect("flyway", "INDEX");
        assertThat(index.get("counts").get("failed").asInt()).isEqualTo(1);
        assertThat(index.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(index.get("migrations").get(0).get("version").asString()).isEqualTo("2");

        ObjectNode failed = service.inspect("flyway", "failed");
        assertThat(failed.get("matchedCount").asInt()).isEqualTo(1);
        assertThat(failed.get("migrations").get(0).get("script").asString()).isEqualTo("V2__add_index.sql");
    }

    @Test
    void flywayFallsBackToLegacyRootFlywayBeansWhenContextsAreEmptyAndAvoidsDuplicates() {
        when(actuatorClient.getJson("/flyway")).thenReturn(jsonMapper.readTree("""
                {"contexts":{"application":{}},
                 "flywayBeans":{"flyway":{"migrations":[
                   {"version":"1","description":"legacy root","script":"V1__legacy.sql","type":"SQL","state":"SUCCESS"}
                 ]}}}
                """));
        ObjectNode fallback = service.inspect("flyway", null);
        assertThat(fallback.get("counts").get("migrations").asInt()).isEqualTo(1);
        assertThat(fallback.get("migrations").get(0).get("script").asString()).isEqualTo("V1__legacy.sql");

        when(actuatorClient.getJson("/flyway")).thenReturn(jsonMapper.readTree("""
                {"contexts":{"application":{"flywayBeans":{"flyway":{"migrations":[
                   {"version":"1","description":"from contexts","script":"V1__contexts.sql","type":"SQL","state":"SUCCESS"}
                 ]}}}},
                 "flywayBeans":{"flyway":{"migrations":[
                   {"version":"2","description":"from root","script":"V2__root.sql","type":"SQL","state":"SUCCESS"}
                 ]}}}
                """));
        ObjectNode both = service.inspect("flyway", null);
        assertThat(both.get("counts").get("migrations").asInt()).isEqualTo(1);
        assertThat(both.get("migrations").get(0).get("script").asString()).isEqualTo("V1__contexts.sql");
    }

    // -------------------------------------------------------------- validation

    @Test
    void rejectsInvalidSectionsAndOverlongFiltersBeforeFetchingAnything() {
        assertCode("INVALID_SECTION", () -> service.inspect(null, null));
        assertCode("INVALID_SECTION", () -> service.inspect("  ", null));
        assertCode("INVALID_SECTION", () -> service.inspect("threaddump", null));
        assertCode("INVALID_SECTION", () -> service.inspect("env;DROP TABLE x", null));
        assertCode("FILTER_TOO_LONG", () -> service.inspect("beans", "x".repeat(501)));
        verifyNoInteractions(actuatorClient);
    }

    @Test
    void sectionIsTrimmedAndCaseInsensitive() {
        when(actuatorClient.getJson("/beans")).thenReturn(jsonMapper.readTree("{\"contexts\":{}}"));

        ObjectNode out = service.inspect("  BeAnS ", "  ");

        assertThat(out.get("section").asString()).isEqualTo("beans");
        assertThat(out.has("filter")).isFalse();
        assertThat(out.get("totalCount").asInt()).isZero();
    }
}
