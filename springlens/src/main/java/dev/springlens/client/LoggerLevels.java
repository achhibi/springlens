package dev.springlens.client;

/**
 * Pair of logger levels as returned by
 * {@code GET /actuator/loggers/{name}}.
 *
 * @param configuredLevel explicitly configured level, or {@code null} if the logger inherits
 *        its effective level
 * @param effectiveLevel effective level applied by the logging system
 */
public record LoggerLevels(String configuredLevel, String effectiveLevel) {
}
