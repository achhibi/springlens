package dev.springlens.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON mapper configuration for SpringLens (Jackson 3).
 */
@Configuration
public class JsonConfig {

    /**
     * Creates the JSON configuration (the mapper is declared by the {@code @Bean} method).
     */
    public JsonConfig() {
    }

    /**
     * Creates the {@link JsonMapper} dedicated to SpringLens payloads. The MCP server owns its own
     * {@code mcpServerJsonMapper} bean ({@code defaultCandidate=false}); marking this one
     * {@link Primary} avoids any injection ambiguity.
     *
     * <p>Null properties of POJOs and records are omitted ({@link JsonInclude.Include#NON_NULL}).
     * This does not affect {@code ObjectNode} trees, where an explicit JSON {@code null} is kept
     * on purpose (for example {@code httpStatus}) to preserve the tool output contracts.</p>
     *
     * @return a Jackson 3 mapper that omits null POJO properties
     */
    @Bean
    @Primary
    public JsonMapper springLensJsonMapper() {
        return JsonMapper.builder()
                .changeDefaultPropertyInclusion(
                        value -> value.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
    }
}
