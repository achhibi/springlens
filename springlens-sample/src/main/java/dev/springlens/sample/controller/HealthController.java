package dev.springlens.sample.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * Health check endpoint for testing SpringLens with simple GET requests.
 */
@RestController
@RequestMapping("/api")
public class HealthController {

	private static final Logger logger = LoggerFactory.getLogger(HealthController.class);

	@GetMapping("/health")
	public ResponseEntity<Map<String, Object>> health() {
		logger.info("Health check requested");
		Map<String, Object> response = new HashMap<>();
		response.put("status", "UP");
		response.put("timestamp", System.currentTimeMillis());
		response.put("application", "springlens-sample");
		response.put("version", "1.0.0");
		return ResponseEntity.ok(response);
	}

	@GetMapping("/ready")
	public ResponseEntity<Map<String, String>> readiness() {
		logger.debug("Readiness check requested");
		Map<String, String> response = new HashMap<>();
		response.put("ready", "true");
		response.put("database", "connected");
		return ResponseEntity.ok(response);
	}
}
