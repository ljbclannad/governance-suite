package com.health.agent.engine;

import com.lx.governance.agentplatform.model.PromptTemplateDescriptor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RenderedPrompt {
    private PromptTemplateDescriptor descriptor;
    private String content;
}
