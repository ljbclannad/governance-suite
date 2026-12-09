package com.health.agent.tool;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Tool {
    private String name, description;
    private ToolRiskLevel riskLevel;
    private Map<String, Object> inputSchema;
    private ToolExecutor executor;
}
