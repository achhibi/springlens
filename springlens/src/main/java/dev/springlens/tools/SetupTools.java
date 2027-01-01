package dev.springlens.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import dev.springlens.service.SetupDiagnosisService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Point d'entrée MCP de l'outil {@code diagnose_setup}.
 *
 * <p>La description de la méthode annotée {@link Tool} reste en anglais car elle constitue le
 * contrat lu par le modèle client ; la logique métier est dans {@link SetupDiagnosisService}.</p>
 */
@Component
public class SetupTools {

    private final SetupDiagnosisService setupDiagnosisService;
    private final JsonMapper jsonMapper;

    /**
     * Crée le point d'entrée MCP de {@code diagnose_setup}.
     *
     * @param setupDiagnosisService service de diagnostic de configuration
     * @param jsonMapper mapper JSON utilisé par {@link ToolResults} pour sérialiser la réponse
     */
    public SetupTools(SetupDiagnosisService setupDiagnosisService, JsonMapper jsonMapper) {
        this.setupDiagnosisService = setupDiagnosisService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Exécute l'outil MCP {@code diagnose_setup}.
     *
     * @return le diagnostic JSON structuré, ou un objet d'erreur stable
     */
    @Tool(name = "diagnose_setup",
            description = "Check SpringLens configuration and connectivity without changing anything: validates "
                    + "target/Actuator/JDBC URLs and the localhost-only policy, probes Actuator health and endpoint "
                    + "exposure (beans, conditions, mappings, env, flyway, loggers, metrics, threaddump), checks the "
                    + "configured log file and PostgreSQL connectivity plus pg_stat_statements availability. Returns an "
                    + "overall status (OK, WARN or FAIL), counts and a list of checks with name, status, message, "
                    + "optional error code and hint. Never returns secrets.")
    public String diagnoseSetup() {
        return ToolResults.run(jsonMapper, "diagnose_setup",
                () -> setupDiagnosisService.diagnose());
    }
}
