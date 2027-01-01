package dev.springlens.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.client.ActuatorClient;
import dev.springlens.json.JsonNodes;
import dev.springlens.security.SecretMasker;
import dev.springlens.service.ThreadDumpAnalyzer.ThreadRef;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static dev.springlens.json.JsonNodes.longOrNull;
import static dev.springlens.json.JsonNodes.longOrDefault;
import static dev.springlens.json.JsonNodes.putNumberIfPresent;
import static dev.springlens.json.JsonNodes.nonBlankText;

/**
 * Implémente l'outil {@code inspect_threads} : lit {@code /actuator/threaddump} et retourne des
 * compteurs par état, les cycles d'attente de verrous détectés et les threads filtrés avec leurs
 * verrous et le début de leur pile.
 *
 * <p>Les compteurs et les cycles de deadlock sont calculés sur <strong>tous</strong> les threads,
 * avant filtrage ou plafonnement, pour qu'un filtre ne masque jamais un blocage global. Les noms
 * de threads, verrous et frames sont masqués et tronqués ; le nombre de frames par thread est
 * borné par {@code maxStackFrames} (0 à {@value #MAX_STACK_FRAMES}).</p>
 */
@Service
public class ThreadDumpService {

    /** Nombre maximal de threads détaillés renvoyés. */
    public static final int MAX_THREADS = 200;

    /** Nombre maximal de frames de pile renvoyées par thread. */
    public static final int MAX_STACK_FRAMES = 50;

    /** Nombre maximal de cycles de deadlock renvoyés. */
    public static final int MAX_CYCLES = 20;

    private static final int MAX_TEXT_CHARS = 300;

    private final ActuatorClient actuatorClient;
    private final JsonMapper jsonMapper;

    /**
     * Crée le service d'inspection des threads.
     *
     * @param actuatorClient client des endpoints Actuator
     * @param jsonMapper mapper Jackson utilisé pour construire la réponse
     */
    public ThreadDumpService(ActuatorClient actuatorClient, JsonMapper jsonMapper) {
        this.actuatorClient = actuatorClient;
        this.jsonMapper = jsonMapper;
    }

    private record ThreadData(JsonNode node, String name, Long id, String state, long lockOwnerId, String lockOwnerName,
            String lockName, List<String> frames) {
    }

    /**
     * Inspecte le vidage de threads de l'application cible.
     *
     * @param threadFilter filtre optionnel insensible à la casse sur le nom du thread
     * @param onlyBlocked {@code true} pour ne retourner que les threads à l'état {@code BLOCKED}
     * @param maxStackFrames nombre maximal de frames par thread (0 à 50, défaut 10)
     * @return la réponse JSON compacte du vidage de threads
     * @throws SpringLensException code {@link ErrorCodes#FILTER_TOO_LONG} ou
     *         {@link ErrorCodes#INVALID_ARGUMENT} pour des paramètres invalides,
     *         {@link ErrorCodes#ACTUATOR_INVALID_RESPONSE} si le payload n'a pas de tableau
     *         {@code threads}, ou une erreur Actuator générique
     */
    public ObjectNode inspect(String threadFilter, Boolean onlyBlocked, Integer maxStackFrames) {
        String filter = ToolArguments.optionalFilter(threadFilter, ToolArguments.MAX_FILTER_LENGTH);
        boolean blockedOnly = ToolArguments.defaultBoolean(onlyBlocked, false);
        int maxFrames = ToolArguments.boundedInt(maxStackFrames, 10, 0, MAX_STACK_FRAMES, "maxStackFrames");

        JsonNode raw = SecretMasker.maskNode(actuatorClient.getJson("/threaddump"));
        JsonNode threadsNode = raw == null ? null : raw.get("threads");
        if (threadsNode == null || !threadsNode.isArray()) {
            throw new SpringLensException(ErrorCodes.ACTUATOR_INVALID_RESPONSE,
                    "Actuator threaddump endpoint did not return a 'threads' array.",
                    "Expose the threaddump endpoint in the target application.");
        }

        List<ThreadData> allThreads = new ArrayList<>();
        int runnable = 0;
        int blocked = 0;
        int waiting = 0;
        int timedWaiting = 0;
        int newCount = 0;
        int terminated = 0;
        int other = 0;
        for (JsonNode threadNode : threadsNode) {
            if (threadNode == null || !threadNode.isObject()) {
                continue;
            }
            String name = nonBlankText(threadNode.get("threadName"));
            Long id = longOrNull(threadNode.get("threadId"));
            String state = normalizeState(nonBlankText(threadNode.get("threadState")));
            long ownerId = longOrDefault(threadNode.get("lockOwnerId"), -1L);
            String ownerName = nonBlankText(threadNode.get("lockOwnerName"));
            String lockName = nonBlankText(threadNode.get("lockName"));
            List<String> frames = extractFrames(threadNode.get("stackTrace"));
            allThreads.add(new ThreadData(threadNode, name, id, state, ownerId, ownerName, lockName, frames));
            switch (state) {
                case "RUNNABLE" -> runnable++;
                case "BLOCKED" -> blocked++;
                case "WAITING" -> waiting++;
                case "TIMED_WAITING" -> timedWaiting++;
                case "NEW" -> newCount++;
                case "TERMINATED" -> terminated++;
                default -> other++;
            }
        }

        List<ThreadRef> refs = new ArrayList<>(allThreads.size());
        long syntheticId = -1L;
        for (ThreadData thread : allThreads) {
            long id = thread.id() != null ? thread.id() : syntheticId--;
            refs.add(new ThreadRef(id, thread.name(), thread.lockOwnerId()));
        }
        List<List<String>> cycles = ThreadDumpAnalyzer.deadlockCycles(refs);
        boolean cyclesTruncated = cycles.size() > MAX_CYCLES;

        List<ThreadData> matched = new ArrayList<>();
        for (ThreadData thread : allThreads) {
            if (blockedOnly && !"BLOCKED".equals(thread.state())) {
                continue;
            }
            if (filter != null) {
                if (thread.name() == null
                        || !thread.name().toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT))) {
                    continue;
                }
            }
            matched.add(thread);
        }

        ObjectNode out = jsonMapper.createObjectNode();
        JsonNodes.putIfNotNull(out, "threadFilter", filter);
        out.put("onlyBlocked", blockedOnly);
        out.put("maxStackFrames", maxFrames);
        out.put("totalThreads", allThreads.size());
        ObjectNode counts = out.putObject("counts");
        counts.put("runnable", runnable);
        counts.put("blocked", blocked);
        counts.put("waiting", waiting);
        counts.put("timedWaiting", timedWaiting);
        counts.put("new", newCount);
        counts.put("terminated", terminated);
        counts.put("other", other);
        out.put("deadlockDetected", !cycles.isEmpty());
        ArrayNode cyclesNode = out.putArray("deadlockCycles");
        cycles.stream().limit(MAX_CYCLES).forEach(cycle -> {
            ArrayNode cycleNode = cyclesNode.addArray();
            cycle.forEach(cycleNode::add);
        });
        out.put("matchedCount", matched.size());
        int returned = Math.min(matched.size(), MAX_THREADS);
        out.put("count", returned);
        out.put("truncated", matched.size() > MAX_THREADS || cyclesTruncated);
        ArrayNode threadsArray = out.putArray("threads");
        for (int i = 0; i < returned; i++) {
            threadsArray.add(projectThread(matched.get(i), maxFrames));
        }
        return out;
    }

    private ObjectNode projectThread(ThreadData thread, int maxFrames) {
        JsonNode source = thread.node();
        ObjectNode out = jsonMapper.createObjectNode();
        out.put("threadName", ToolArguments.maskAndTruncate(thread.name() == null ? "" : thread.name(), MAX_TEXT_CHARS));
        if (thread.id() != null) {
            out.put("threadId", thread.id());
        }
        out.put("state", thread.state());
        if (thread.lockName() != null) {
            out.put("lockName", ToolArguments.maskAndTruncate(thread.lockName(), MAX_TEXT_CHARS));
        }
        if (thread.lockOwnerName() != null) {
            out.put("lockOwnerName", ToolArguments.maskAndTruncate(thread.lockOwnerName(), MAX_TEXT_CHARS));
        }
        if (thread.lockOwnerId() >= 0) {
            out.put("lockOwnerId", thread.lockOwnerId());
        }
        putNumberIfPresent(out, "blockedTimeMs", source.get("blockedTime"));
        putNumberIfPresent(out, "blockedCount", source.get("blockedCount"));
        putNumberIfPresent(out, "waitedTimeMs", source.get("waitedTime"));
        putNumberIfPresent(out, "waitedCount", source.get("waitedCount"));
        ArrayNode stack = out.putArray("stackTrace");
        int frameCount = Math.min(thread.frames().size(), maxFrames);
        for (int i = 0; i < frameCount; i++) {
            stack.add(ToolArguments.maskAndTruncate(thread.frames().get(i), MAX_TEXT_CHARS));
        }
        out.put("stackTraceTruncated", thread.frames().size() > maxFrames);
        return out;
    }

    private static List<String> extractFrames(JsonNode stackTrace) {
        if (stackTrace == null || !stackTrace.isArray()) {
            return List.of();
        }
        List<String> frames = new ArrayList<>();
        for (JsonNode frameNode : stackTrace) {
            if (frameNode.isString()) {
                String frame = frameNode.asString();
                if (frame != null) {
                    frames.add(frame);
                }
                continue;
            }
            if (!frameNode.isObject()) {
                continue;
            }
            String className = nonBlankText(frameNode.get("className"));
            String methodName = nonBlankText(frameNode.get("methodName"));
            String fileName = nonBlankText(frameNode.get("fileName"));
            Long lineNumber = longOrNull(frameNode.get("lineNumber"));
            StringBuilder frame = new StringBuilder();
            if (className != null) {
                frame.append(className);
            }
            if (methodName != null) {
                if (frame.length() > 0) {
                    frame.append('.');
                }
                frame.append(methodName);
            }
            frame.append('(');
            if (fileName != null) {
                frame.append(fileName);
                if (lineNumber != null && lineNumber > 0) {
                    frame.append(':').append(lineNumber);
                }
            }
            else {
                frame.append("Unknown Source");
            }
            frame.append(')');
            frames.add(frame.toString());
        }
        return frames;
    }

    private static String normalizeState(String state) {
        if (state == null) {
            return "UNKNOWN";
        }
        return state.trim().toUpperCase(Locale.ROOT);
    }

}
