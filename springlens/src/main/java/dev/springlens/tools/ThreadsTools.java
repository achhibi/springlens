package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import dev.springlens.service.ThreadDumpService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code inspect_threads}.
 *
 * <p>La description et les paramètres de la méthode annotée {@link Tool} restent en anglais car
 * ils constituent le contrat lu par le modèle client ; la logique métier est dans
 * {@link ThreadDumpService}.</p>
 */
@Component
public class ThreadsTools {

    private final ThreadDumpService threadDumpService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code inspect_threads}.
     *
     * @param threadDumpService service d'analyse du vidage de threads
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public ThreadsTools(ThreadDumpService threadDumpService, JsonMapper jsonMapper) {
        this.threadDumpService = threadDumpService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code inspect_threads}.
     *
     * @param threadFilter filtre optionnel sur le nom de thread
     * @param onlyBlocked ne conserver que les threads à l'état {@code BLOCKED}
     * @param maxStackFrames nombre maximal de frames de pile par thread
     * @return la réponse JSON compacte, ou un objet d'erreur stable
     */
    @Tool(name = "inspect_threads",
            description = "Inspect the target JVM thread dump from Actuator /actuator/threaddump: returns counts per "
                    + "thread state, detects lock-wait deadlock cycles across ALL threads, and details threads with "
                    + "lock information and the top of their stack (masked and truncated). Optional case-insensitive "
                    + "threadFilter on thread name, onlyBlocked=true to restrict detailed threads to state BLOCKED, and "
                    + "maxStackFrames (0-50, default 10). Up to 200 threads are detailed; counters and deadlock cycles "
                    + "always cover every thread. Requires the Actuator threaddump endpoint.")
    public String inspectThreads(
            @ToolParam(required = false, description = "Optional case-insensitive substring filter on thread name, e.g. http-nio or OrderWorker.") String threadFilter,
            @ToolParam(required = false, description = "If true, only include threads whose state is BLOCKED; default false.") Boolean onlyBlocked,
            @ToolParam(required = false, description = "Number of stack frames returned per thread (0-50); default 10.") Integer maxStackFrames) {
        return ToolResults.run(jsonMapper, "inspect_threads",
                () -> threadDumpService.inspect(threadFilter, onlyBlocked, maxStackFrames));
    }
}
