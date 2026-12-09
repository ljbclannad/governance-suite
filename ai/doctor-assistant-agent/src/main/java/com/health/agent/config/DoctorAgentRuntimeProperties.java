package com.health.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "doctor.agent.runtime")
public class DoctorAgentRuntimeProperties {
    private int maxSteps = 15, protocolRepairAttempts = 1;
    private boolean useMock = false;
}
