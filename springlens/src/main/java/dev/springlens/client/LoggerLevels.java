package dev.springlens.client;

/**
 * Paire de niveaux d'un logger telle que retournée par
 * {@code GET /actuator/loggers/{name}}.
 *
 * @param configuredLevel niveau configuré explicitement, ou {@code null} si le logger hérite de
 *        son niveau effectif
 * @param effectiveLevel niveau effectif appliqué par le système de log
 */
public record LoggerLevels(String configuredLevel, String effectiveLevel) {
}
