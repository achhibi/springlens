package dev.springlens.sample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Configuration;

/**
 * Sample Spring Boot application for SpringLens testing.
 *
 * This application demonstrates common patterns:
 * - REST endpoints with various HTTP methods
 * - JPA entities and repositories
 * - Service layer with business logic
 * - Database queries (including N+1 scenarios)
 * - Logging at different levels
 *
 * Start with: mvn spring-boot:run
 * Then use SpringLens to inspect this application via its Actuator.
 */
@SpringBootApplication
@Configuration
public class SampleApplication {

	public static void main(String[] args) {
		SpringApplication.run(SampleApplication.class, args);
	}
}
