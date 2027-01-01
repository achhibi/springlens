package dev.springlens.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class SecretMaskerTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void sensitiveKeyDetectionIsCaseInsensitiveSubstringMatching() {
        List<String> sensitive = List.of(
                "password", "PASSWORD", "spring.datasource.password", "db.password",
                "secret", "clientSecret", "my_secret_value",
                "token", "accessToken", "X-Auth-Token",
                "key", "apiKey", "api_key", "X-Api-Key", "private-key",
                "credential", "credentials", "dbCredentials",
                "auth", "authorization", "Authorization", "X-Auth",
                "jwt", "JWT_SECRET", "jwtToken",
                "cookie", "Cookie", "Set-Cookie");
        for (String key : sensitive) {
            assertThat(SecretMasker.isSensitiveKey(key)).as(key).isTrue();
        }
        for (String key : List.of("name", "username", "spring.datasource.url", "server.port", "Accept", "Content-Type", "")) {
            assertThat(SecretMasker.isSensitiveKey(key)).as(key).isFalse();
        }
        assertThat(SecretMasker.isSensitiveKey(null)).isFalse();
    }

    @Test
    void masksAllSensitiveEntriesOfAFlatMapAndDoesNotMutateTheInput() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("spring.datasource.password", "s3cr3t");
        input.put("spring.datasource.username", "app");
        input.put("apiKey", "k-123");
        input.put("jwt", "header.payload.signature");
        input.put("cookie", "SESSION=abc");
        input.put("auth", "Basic dXNlcjpwYXNz");
        input.put("normal", "visible");

        Map<String, Object> masked = SecretMasker.maskMap(input);

        assertThat(masked.get("spring.datasource.password")).isEqualTo(SecretMasker.MASK);
        assertThat(masked.get("apiKey")).isEqualTo(SecretMasker.MASK);
        assertThat(masked.get("jwt")).isEqualTo(SecretMasker.MASK);
        assertThat(masked.get("cookie")).isEqualTo(SecretMasker.MASK);
        assertThat(masked.get("auth")).isEqualTo(SecretMasker.MASK);
        assertThat(masked.get("spring.datasource.username")).isEqualTo("app");
        assertThat(masked.get("normal")).isEqualTo("visible");
        // Input map is untouched.
        assertThat(input.get("spring.datasource.password")).isEqualTo("s3cr3t");
        assertThat(input.get("apiKey")).isEqualTo("k-123");
    }

    @Test
    void masksHeadersIncludingAuthorizationApiKeyAndCookie() {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer abc.def.ghi");
        headers.put("X-Api-Key", "secret-key");
        headers.put("Cookie", "JSESSIONID=123");
        headers.put("Accept", "application/json");
        headers.put("X-Request-Id", "req-1");

        Map<String, Object> masked = SecretMasker.maskHeaders(headers);

        assertThat(masked)
                .containsEntry("Authorization", SecretMasker.MASK)
                .containsEntry("X-Api-Key", SecretMasker.MASK)
                .containsEntry("Cookie", SecretMasker.MASK)
                .containsEntry("Accept", "application/json")
                .containsEntry("X-Request-Id", "req-1");
        assertThat(masked.toString()).doesNotContain("abc.def.ghi", "secret-key", "JSESSIONID");
    }

    @Test
    @SuppressWarnings("unchecked")
    void masksNestedStructuresSuchAsActuatorEnvironment() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("token", "tok-1");
        nested.put("region", "eu-west-1");
        Map<String, Object> deeper = new LinkedHashMap<>();
        deeper.put("clientSecret", "cs-1");
        deeper.put("endpoint", "https://service.example");
        nested.put("oidc", deeper);

        Map<String, Object> env = new LinkedHashMap<>();
        env.put("spring.datasource.password", "db-pass");
        env.put("nested", nested);
        env.put("list", List.of(Map.of("apiKey", "key-in-list"), "plain"));
        env.put("array", new String[] { "a", "b" });

        Map<String, Object> masked = (Map<String, Object>) SecretMasker.maskValue(env);

        assertThat(masked.get("spring.datasource.password")).isEqualTo(SecretMasker.MASK);
        Map<String, Object> maskedNested = (Map<String, Object>) masked.get("nested");
        assertThat(maskedNested.get("token")).isEqualTo(SecretMasker.MASK);
        assertThat(maskedNested.get("region")).isEqualTo("eu-west-1");
        Map<String, Object> maskedDeeper = (Map<String, Object>) maskedNested.get("oidc");
        assertThat(maskedDeeper.get("clientSecret")).isEqualTo(SecretMasker.MASK);
        assertThat(maskedDeeper.get("endpoint")).isEqualTo("https://service.example");
        List<Object> maskedList = (List<Object>) masked.get("list");
        assertThat(((Map<String, Object>) maskedList.get(0)).get("apiKey")).isEqualTo(SecretMasker.MASK);
        assertThat(maskedList.get(1)).isEqualTo("plain");
        assertThat(masked.get("array")).isEqualTo(List.of("a", "b"));
    }

    @Test
    void masksJsonTreesWithoutMutatingTheOriginal() {
        String json = """
                {
                  "activeProfiles": ["local"],
                  "propertySources": [
                    {
                      "name": "applicationConfig",
                      "properties": {
                        "spring.datasource.password": {"value": "s3cr3t"},
                        "spring.datasource.url": {"value": "jdbc:postgresql://localhost:5432/app"},
                        "security.jwt.secret": {"value": {"nested": "value"}},
                        "items": [{"accessToken": "tok-123", "label": "keep"}]
                      }
                    }
                  ]
                }
                """;
        JsonNode original = jsonMapper.readTree(json);
        String originalSnapshot = original.toString();

        JsonNode masked = SecretMasker.maskNode(original);

        JsonNode props = masked.get("propertySources").get(0).get("properties");
        // A sensitive key masks its whole value, including the Actuator {value, origin} descriptor.
        assertThat(props.get("spring.datasource.password").asString()).isEqualTo(SecretMasker.MASK);
        assertThat(props.get("spring.datasource.url").get("value").asString()).isEqualTo("jdbc:postgresql://localhost:5432/app");
        assertThat(props.get("security.jwt.secret").asString()).isEqualTo(SecretMasker.MASK);
        assertThat(props.get("items").get(0).get("accessToken").asString()).isEqualTo(SecretMasker.MASK);
        assertThat(props.get("items").get(0).get("label").asString()).isEqualTo("keep");
        assertThat(masked.toString()).doesNotContain("s3cr3t", "tok-123");
        // No mutation of the input tree.
        assertThat(original.toString()).isEqualTo(originalSnapshot);
        assertThat(props(original).get("spring.datasource.password").get("value").asString()).isEqualTo("s3cr3t");
    }

    @Test
    void masksTextValuesInNestedObjectsAndArraysWithoutMutatingTheOriginal() {
        String json = """
                {
                  "origin": "https://reader:s3cr3t@localhost:5432/app",
                  "note": "Authorization: Bearer abc.def.ghi",
                  "nested": {"message": "token=tok-123", "keep": "visible"},
                  "list": ["password=hunter2", {"label": "api_key: XYZ987"}]
                }
                """;
        JsonNode original = jsonMapper.readTree(json);
        String snapshot = original.toString();

        JsonNode masked = SecretMasker.maskNode(original);

        assertThat(masked.get("origin").asString()).contains("***MASKED***").doesNotContain("s3cr3t");
        assertThat(masked.get("note").asString()).contains("***MASKED***").doesNotContain("abc.def.ghi");
        assertThat(masked.get("nested").get("message").asString()).contains("***MASKED***").doesNotContain("tok-123");
        assertThat(masked.get("nested").get("keep").asString()).isEqualTo("visible");
        assertThat(masked.get("list").get(0).asString()).contains("***MASKED***").doesNotContain("hunter2");
        assertThat(masked.get("list").get(1).get("label").asString()).contains("***MASKED***")
                .doesNotContain("XYZ987");
        assertThat(masked.toString()).doesNotContain("s3cr3t", "abc.def.ghi", "tok-123", "hunter2", "XYZ987");
        assertThat(original.toString()).isEqualTo(snapshot);
    }

    @Test
    void maskTextMasksBearerBasicCredentialsUrlUserInfoAndKeyValuePairs() {
        assertThat(SecretMasker.maskText("Authorization: Bearer abc.def.ghi")).doesNotContain("abc.def.ghi")
                .contains(SecretMasker.MASK);
        assertThat(SecretMasker.maskText("authorization=Basic dXNlcjpwYXNz")).doesNotContain("dXNlcjpwYXNz")
                .contains(SecretMasker.MASK);
        assertThat(SecretMasker.maskText("url=jdbc:postgresql://reader:s3cr3t@localhost:5432/app"))
                .doesNotContain("s3cr3t").contains("***MASKED***@localhost");
        assertThat(SecretMasker.maskText("{\"password\":\"hunter2\",\"user\":\"bob\"}"))
                .doesNotContain("hunter2").contains("\"password\":\"***MASKED***\"").contains("\"user\":\"bob\"");
        assertThat(SecretMasker.maskText("token=abc123&page=2")).doesNotContain("abc123").contains("page=2");
        assertThat(SecretMasker.maskText("api_key: XYZ987")).doesNotContain("XYZ987");
        assertThat(SecretMasker.maskText("nothing sensitive here")).isEqualTo("nothing sensitive here");
        assertThat(SecretMasker.maskText(null)).isNull();
    }

    @Test
    void maskTextMasksNakedJwtsAndWellKnownApiKeys() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJib2IifQ.dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        assertThat(SecretMasker.maskText("rejected token " + jwt + " for user"))
                .isEqualTo("rejected token " + SecretMasker.MASK + " for user");
        assertThat(SecretMasker.maskText("unsigned eyJhbGciOiJub25lIn0.eyJzdWIiOiJib2IifQ. end"))
                .isEqualTo("unsigned " + SecretMasker.MASK + " end");
        for (String key : List.of("sk-proj-abcdefghijklmnopqrstuvwxyz0123", "ghp_abcdefghijklmnopqrstuvwxyz0123456789",
                "gho_ABCDEFGHIJKLMNOPQRSTUVWXYZ012345", "AKIAIOSFODNN7EXAMPLE", "xoxb-123456789012-abcdefghijkl")) {
            String masked = SecretMasker.maskText("calling api with " + key + ", retrying");
            assertThat(masked).as(key).isEqualTo("calling api with " + SecretMasker.MASK + ", retrying");
        }
        // Ordinary words sharing a prefix are kept.
        for (String text : List.of("task-manager started", "locale sk-SK", "risk-free-path", "AKIA short",
                "eyJ alone", "ghp_short")) {
            assertThat(SecretMasker.maskText(text)).as(text).isEqualTo(text);
        }
    }

    @Test
    void maskNodeMasksNakedTokensInNestedValuesWithoutMutation() {
        ObjectNode root = jsonMapper.createObjectNode();
        root.putObject("error").putArray("details").add("GitHub rejected ghp_abcdefghijklmnopqrstuvwxyz0123456789");
        String snapshot = root.toString();

        JsonNode masked = SecretMasker.maskNode(root);

        assertThat(masked.get("error").get("details").get(0).asString()).isEqualTo("GitHub rejected " + SecretMasker.MASK);
        assertThat(root.toString()).isEqualTo(snapshot);
    }

    private static JsonNode props(JsonNode original) {
        return original.get("propertySources").get(0).get("properties");
    }

    @Test
    void maskNodeHandlesNullAndEmptyStructures() {
        assertThat(SecretMasker.maskNode(null)).isNull();
        ObjectNode empty = jsonMapper.createObjectNode();
        assertThat(SecretMasker.maskNode(empty)).isEqualTo(empty);
        List<Object> emptyList = new ArrayList<>();
        assertThat(SecretMasker.maskValue(emptyList)).isEqualTo(emptyList);
        assertThat(SecretMasker.maskValue(null)).isNull();
    }
}
