package dev.springlens.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Analyse pure d'un vidage de threads Actuator : détection des cycles d'attente de verrous à
 * partir des liens {@code threadId -> lockOwnerId}.
 *
 * <p>Un cycle est signalé lorsque la chaîne des propriétaires de verrous revient sur un thread
 * déjà visité. Chaque cycle est ramené à une forme canonique (rotation pour commencer par le plus
 * petit identifiant) pour n'être retourné qu'une fois.</p>
 */
public final class ThreadDumpAnalyzer {

    private ThreadDumpAnalyzer() {
    }

    /**
     * Référence minimale d'un thread pour la détection de cycles.
     *
     * @param id identifiant du thread
     * @param name nom du thread
     * @param lockOwnerId identifiant du propriétaire du verrou attendu, ou valeur négative
     */
    public record ThreadRef(long id, String name, long lockOwnerId) {
    }

    /**
     * Détecte les cycles d'attente de verrous.
     *
     * @param threads threads du vidage (éventuellement vide)
     * @return les cycles, chacun sous forme de liste de noms de threads dans l'ordre du cycle ;
     *         jamais {@code null}
     */
    public static List<List<String>> deadlockCycles(List<ThreadRef> threads) {
        if (threads == null || threads.isEmpty()) {
            return List.of();
        }
        Map<Long, ThreadRef> byId = new HashMap<>();
        for (ThreadRef thread : threads) {
            byId.put(thread.id(), thread);
        }
        List<Long> ids = new ArrayList<>(byId.keySet());
        ids.sort(Comparator.naturalOrder());
        Set<List<Long>> canonicalCycles = new LinkedHashSet<>();
        for (Long start : ids) {
            Map<Long, Integer> position = new HashMap<>();
            List<Long> path = new ArrayList<>();
            Long current = start;
            while (current != null && byId.containsKey(current)) {
                Integer seenAt = position.get(current);
                if (seenAt != null) {
                    List<Long> cycle = new ArrayList<>(path.subList(seenAt, path.size()));
                    canonicalCycles.add(canonicalize(cycle));
                    break;
                }
                if (path.size() > byId.size()) {
                    break;
                }
                position.put(current, path.size());
                path.add(current);
                ThreadRef ref = byId.get(current);
                current = ref.lockOwnerId() >= 0 ? Long.valueOf(ref.lockOwnerId()) : null;
            }
        }
        List<List<String>> result = new ArrayList<>();
        for (List<Long> cycle : canonicalCycles) {
            List<String> names = new ArrayList<>(cycle.size());
            for (Long id : cycle) {
                ThreadRef ref = byId.get(id);
                names.add(ref == null || ref.name() == null ? String.valueOf(id) : ref.name());
            }
            result.add(List.copyOf(names));
        }
        return List.copyOf(result);
    }

    private static List<Long> canonicalize(List<Long> cycle) {
        if (cycle.isEmpty()) {
            return List.of();
        }
        int minIndex = 0;
        for (int i = 1; i < cycle.size(); i++) {
            if (cycle.get(i) < cycle.get(minIndex)) {
                minIndex = i;
            }
        }
        List<Long> result = new ArrayList<>(cycle.size());
        for (int i = 0; i < cycle.size(); i++) {
            result.add(cycle.get((minIndex + i) % cycle.size()));
        }
        return List.copyOf(result);
    }
}
