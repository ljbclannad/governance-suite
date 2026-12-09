package com.health.agent.config;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "agent.follow-up-reminder")
public class FollowUpReminderProperties {
    private final Map<String, String> doctors = new HashMap<>();
    public String assignedDoctor(String customerId) {
        String d = doctors.get(customerId);
        return d == null || d.isBlank() ? null : d;
    }
    public Map<String, String> getDoctors() { return doctors; }
}
