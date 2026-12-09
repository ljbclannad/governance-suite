package com.health.agent.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "doctor.agent.platform")
public class DoctorAgentPlatformProperties {
    private String workflowId = "doctor-patient-task-v1", platformAgentId = "doctor-assistant-agent", toolVersion = "doctor-toolkit-v1";
    private boolean fallbackToTemplateOnAgentError = true;
    private Map<String, List<String>> allowedTools = new LinkedHashMap<>();

    public List<String> resolveAllowedTools(String subAgentId, List<String> defaults) {
        List<String> configured = allowedTools.get(subAgentId);
        return (configured == null || configured.isEmpty())
                ? (defaults != null ? new ArrayList<>(defaults) : List.of()) : new ArrayList<>(configured);
    }
}
