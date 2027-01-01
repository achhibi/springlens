package dev.springlens;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.ConfigurableApplicationContext;

import dev.springlens.config.SpringLensProperties;

/**
 * Entry point of the SpringLens MCP server.
 *
 * <p>SpringLens starts as a local process driven by STDIO: Spring AI MCP reads JSON-RPC
 * messages on {@code stdin} and writes responses on {@code stdout}. All application logs
 * are directed to {@code stderr} (see {@code logback-spring.xml}) to never corrupt the
 * JSON-RPC stream.</p>
 *
 * <p>Configuration is bound from environment variables {@code SPRINGLENS_*}
 * (see {@link SpringLensProperties}).</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SpringLensApplication {

    private static final Logger log = LoggerFactory.getLogger(SpringLensApplication.class);

    /**
     * Creates an instance (instantiated by Spring).
     */
    public SpringLensApplication() {
    }

    /**
     * Starts the Spring Boot context and logs a summary of the active configuration
     * (without password or secrets).
     *
     * @param args command-line arguments passed to Spring Boot
     */
    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(SpringLensApplication.class, args);
        SpringLensProperties properties = context.getBean(SpringLensProperties.class);
        log.info("SpringLens MCP server ready on STDIO (target={}, actuator={}, dbConfigured={}, logFileConfigured={}, allowNonLocalhost={}, oauth2Enabled={})",
                properties.getTargetBaseUrl(), properties.getActuatorBaseUrl(), properties.hasDb(),
                properties.hasLogFile(), properties.isAllowNonLocalhost(), properties.getOauth2().isEnabled());
    }
}
