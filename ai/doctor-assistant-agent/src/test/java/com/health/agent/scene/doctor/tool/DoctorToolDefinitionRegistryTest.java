package com.health.agent.scene.doctor.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import java.util.List;

import com.lx.governance.agentplatform.model.ToolDefinition;
import com.lx.governance.agentplatform.model.ToolIdempotencyPolicy;

class DoctorToolDefinitionRegistryTest {

    @Test
    void shouldExposePlatformLevelToolDefinitions() {
        DoctorToolDefinitionRegistry registry = new DoctorToolDefinitionRegistry();

        ToolDefinition getProfile = registry.findDefinition("get_patient_profile").orElseThrow();
        assertEquals("doctor-assistant-agent", getProfile.getOwner());
        assertEquals("LOW", getProfile.getRiskLevel());
        assertEquals(3_000L, getProfile.getTimeoutMs());
        assertEquals(2, getProfile.getRetryPolicy().getMaxAttempts());
        assertEquals(ToolIdempotencyPolicy.IDEMPOTENT, getProfile.getIdempotencyPolicy());
        assertTrue(getProfile.isAuditEnabled());
        assertEquals(20, getProfile.getQpsLimit());
        assertEquals(3, getProfile.getCircuitBreakerFailureThreshold());

        ToolDefinition createFollowUp = registry.findDefinition("create_follow_up_task").orElseThrow();
        assertEquals(ToolIdempotencyPolicy.NON_IDEMPOTENT, createFollowUp.getIdempotencyPolicy());
        assertEquals(4_000L, createFollowUp.getTimeoutMs());
        assertEquals(1, createFollowUp.getRetryPolicy().getMaxAttempts());
        assertEquals(5, createFollowUp.getQpsLimit());
        assertEquals(2, createFollowUp.getCircuitBreakerFailureThreshold());

        assertTrue(registry.listToolDescriptors().stream()
                .anyMatch(descriptor -> "recommend_medical_review".equals(descriptor.getToolName())));
    }
    @Test
    void knowledgeToolsHaveOneAttemptWithinTheirTimeBudget() {
        var registry = new DoctorToolDefinitionRegistry();
        for (String name : List.of("get_health_knowledge", "search_medical_knowledge", "search_medication_guidance",
                "search_follow_up_protocol", "search_red_flag_guideline", "generate_patient_education_points")) {
            var definition = registry.findDefinition(name).orElseThrow();
            assertEquals(ToolIdempotencyPolicy.CONDITIONAL, definition.getIdempotencyPolicy());
            assertEquals(1, definition.getRetryPolicy().getMaxAttempts());
            assertEquals(3000L, definition.getTimeoutMs());
        }
    }
}
