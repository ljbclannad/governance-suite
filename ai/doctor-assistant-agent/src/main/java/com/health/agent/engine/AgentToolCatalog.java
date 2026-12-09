package com.health.agent.engine;

import com.lx.governance.agentplatform.model.AgentAccessContext;
import com.lx.governance.agentplatform.model.ToolDescriptor;

import java.util.List;

public interface AgentToolCatalog {
    List<ToolDescriptor> listToolDescriptors(AgentAccessContext accessContext);
}
