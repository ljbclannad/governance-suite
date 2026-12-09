package com.health.agent.tool;

import java.util.Map;

@FunctionalInterface
public interface ToolExecutor {
    Object execute(Map<String, Object> input);
}
