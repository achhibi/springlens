package dev.springlens.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Agrège des requêtes SQL normalisées et signale les motifs N+1 potentiels.
 *
 * <p>Une requête n'est signalée que lorsqu'elle a été exécutée strictement plus de
 * {@link #DEFAULT_THRESHOLD} fois ({@code count > 3}, soit 4 fois ou plus). Le compteur rapporté
 * est toujours le compteur exact.</p>
 */
public final class NPlusOneDetector {

    /** Seuil au-delà duquel une requête répétée déclenche une alerte N+1. */
    public static final int DEFAULT_THRESHOLD = 3;

    private NPlusOneDetector() {
    }

    /**
     * Requête normalisée et son nombre d'exécutions.
     *
     * @param sql SQL normalisé (littéraux remplacés par {@code ?})
     * @param count nombre exact d'exécutions
     */
    public record QueryCount(String sql, int count) {
    }

    /**
     * Alerte N+1 pour une requête exécutée plus de {@value #DEFAULT_THRESHOLD} fois.
     *
     * @param sql SQL normalisé
     * @param count nombre exact d'exécutions
     */
    public record Alert(String sql, int count) {
    }

    /**
     * Compte les occurrences de chaque requête normalisée, triées par nombre décroissant puis par
     * SQL croissant. Les valeurs nulles ou blanches sont ignorées.
     *
     * @param normalizedQueries requêtes normalisées dans l'ordre d'exécution, éventuellement {@code null}
     * @return la liste agrégée et immuable, jamais {@code null}
     */
    public static List<QueryCount> aggregate(List<String> normalizedQueries) {
        if (normalizedQueries == null || normalizedQueries.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String query : normalizedQueries) {
            if (query == null || query.isBlank()) {
                continue;
            }
            counts.merge(query, 1, Integer::sum);
        }
        List<QueryCount> result = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            result.add(new QueryCount(entry.getKey(), entry.getValue()));
        }
        result.sort(Comparator.comparingInt(QueryCount::count).reversed().thenComparing(QueryCount::sql));
        return List.copyOf(result);
    }

    /**
     * Retourne les alertes pour les requêtes agrégées dont le compteur dépasse strictement
     * {@value #DEFAULT_THRESHOLD}. L'ordre d'entrée est conservé.
     *
     * @param counts requêtes agrégées, éventuellement {@code null}
     * @return la liste d'alertes, jamais {@code null}
     */
    public static List<Alert> alerts(List<QueryCount> counts) {
        if (counts == null || counts.isEmpty()) {
            return List.of();
        }
        List<Alert> alerts = new ArrayList<>();
        for (QueryCount count : counts) {
            if (count.count() > DEFAULT_THRESHOLD) {
                alerts.add(new Alert(count.sql(), count.count()));
            }
        }
        return List.copyOf(alerts);
    }

    /**
     * Raccourci combinant {@link #aggregate(List)} et {@link #alerts(List)}.
     *
     * @param normalizedQueries requêtes normalisées dans l'ordre d'exécution
     * @return la liste d'alertes, jamais {@code null}
     */
    public static List<Alert> alertsFromQueries(List<String> normalizedQueries) {
        return alerts(aggregate(normalizedQueries));
    }
}
