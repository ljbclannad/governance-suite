package com.health.agent.config;

import com.health.agent.engine.ReActPromptBuilder;
import com.health.agent.engine.subagent.AgentSubAgent;
import com.health.agent.engine.subagent.CarePlanningSubAgent;
import com.health.agent.engine.subagent.DataCollectionSubAgent;
import com.health.agent.engine.subagent.RiskTriageSubAgent;
import com.health.agent.engine.subagent.WeightAnalysisSubAgent;
import com.health.agent.scene.doctor.prompt.DoctorScenePromptTemplate;
import com.lx.governance.agentplatform.model.AgentDefinition;
import com.lx.governance.agentplatform.model.AgentStatus;
import com.lx.governance.agentplatform.model.AgentType;
import com.lx.governance.agentplatform.model.PromptRenderRequest;
import com.lx.governance.agentplatform.model.PromptTemplateDescriptor;
import com.lx.governance.agentplatform.model.PromptTemplateType;
import com.lx.governance.agentplatform.model.ToolDescriptor;
import com.lx.governance.agentplatform.registry.AgentRegistry;
import com.lx.governance.agentplatform.registry.InMemoryAgentRegistry;
import com.lx.governance.agentplatform.runtime.ArtifactRepository;
import com.lx.governance.agentplatform.runtime.ConversationRunLinkRepository;
import com.lx.governance.agentplatform.runtime.InMemoryPromptRegistry;
import com.lx.governance.agentplatform.runtime.InMemoryRunPersistenceRepository;
import com.lx.governance.agentplatform.runtime.PlatformMetricsService;
import com.lx.governance.agentplatform.runtime.PromptRegistry;
import com.lx.governance.agentplatform.runtime.PromptTemplateRenderer;
import com.lx.governance.agentplatform.runtime.RunEventRepository;
import com.lx.governance.agentplatform.runtime.RunPersistenceRepository;
import com.lx.governance.agentplatform.runtime.RunReplayService;
import com.lx.governance.agentplatform.runtime.RunRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DoctorAgentPlatformConfig {
    @Bean public AgentRegistry agentRegistry() { return new InMemoryAgentRegistry(); }
    @Bean public InMemoryRunPersistenceRepository inMemoryRunPersistenceRepository() { return new InMemoryRunPersistenceRepository(); }
    @Bean public PlatformMetricsService platformMetricsService(MeterRegistry registry) { return new PlatformMetricsService(registry); }

    @Bean
    public RunReplayService runReplayService(RunPersistenceRepository persistence, RunRepository runs,
            RunEventRepository events, ArtifactRepository artifacts, ConversationRunLinkRepository links) {
        return new RunReplayService(persistence, runs, events, artifacts, links);
    }

    @Bean
    public PromptRegistry promptRegistry(List<PromptTemplateRenderer> renderers) { return new InMemoryPromptRegistry(renderers); }

    @Bean
    public PromptTemplateRenderer doctorSystemPromptTemplateRenderer(DoctorScenePromptTemplate tpl) {
        return renderer(PromptTemplateType.SYSTEM, "Doctor scene system prompt", r -> tpl.buildSystemPrompt(toolsOf(r)));
    }

    @Bean
    public PromptTemplateRenderer doctorSubAgentPromptTemplateRenderer(DoctorScenePromptTemplate tpl) {
        return renderer(PromptTemplateType.SUB_AGENT_SYSTEM, "Doctor scene sub-agent system prompt",
                r -> tpl.buildSubAgentSystemPrompt((AgentSubAgent) varsOf(r).get("subAgent"), toolsOf(r)));
    }

    @Bean
    public PromptTemplateRenderer doctorProtocolRepairPromptTemplateRenderer() {
        return renderer(PromptTemplateType.PROTOCOL_REPAIR, "Doctor scene protocol repair prompt", r -> """
                你刚才的响应不符合协议，错误是：%s

                请立即重新输出，并且：
                1. 只输出一个合法 JSON 对象
                2. protocolVersion 必须为 "v1"
                3. 不要输出 Markdown 代码块
                4. 不要解释错误，不要附加多余文本
                """.formatted(varsOf(r).getOrDefault("errorMessage", "")));
    }

    @Bean
    CommandLineRunner doctorSubAgentRegistrationRunner(AgentRegistry registry, DoctorAgentPlatformProperties props,
            DataCollectionSubAgent data, WeightAnalysisSubAgent weight, CarePlanningSubAgent care, RiskTriageSubAgent risk) {
        return args -> {
            register(registry, props, data, List.of("patient-data-collection", "follow-up-facts", "history-gathering"));
            register(registry, props, weight, List.of("weight-analysis", "plateau-detection", "adherence-analysis"));
            register(registry, props, care, List.of("care-planning", "follow-up-recommendation", "patient-education"));
            register(registry, props, risk, List.of("risk-triage", "red-flag-review", "human-escalation"));
        };
    }

    private static void register(AgentRegistry registry, DoctorAgentPlatformProperties props, AgentSubAgent sa, List<String> caps) {
        registry.register(AgentDefinition.builder().agentId(sa.agentId()).displayName(sa.name()).agentType(AgentType.SUB_AGENT)
                .capabilities(caps).supportedTaskType("PATIENT_FOLLOW_UP_ANALYSIS")
                .supportedTaskType("RISK_STRATIFICATION_AND_ESCALATION").supportedTaskType("NEXT_FOLLOW_UP_ACTION_RECOMMENDATION")
                .allowedTools(props.resolveAllowedTools(sa.agentId(), sa.preferredToolNames()))
                .riskLevel("MEDIUM").owner(props.getPlatformAgentId()).version("v1").status(AgentStatus.ENABLED)
                .inputSchema(Map.of("goal", "string", "contextSlots", "object", "patientMessage", "string"))
                .outputSchema(Map.of("thinking", "string", "action", "object", "finalAnswer", "object")).build());
    }

    private static PromptTemplateRenderer renderer(PromptTemplateType type, String desc, Function<PromptRenderRequest, String> fn) {
        PromptTemplateDescriptor d = PromptTemplateDescriptor.builder().scene(ReActPromptBuilder.DOCTOR_SCENE)
                .agentId(ReActPromptBuilder.DOCTOR_AGENT).version(ReActPromptBuilder.DEFAULT_PROMPT_VERSION)
                .type(type).description(desc).build();
        return new PromptTemplateRenderer() {
            @Override public PromptTemplateDescriptor descriptor() { return d; }
            @Override public String render(PromptRenderRequest request) { return fn.apply(request); }
        };
    }

    @SuppressWarnings("unchecked")
    private static List<ToolDescriptor> toolsOf(PromptRenderRequest r) {
        return varsOf(r).get("availableTools") instanceof List<?> list ? (List<ToolDescriptor>) list : List.of();
    }

    private static Map<String, Object> varsOf(PromptRenderRequest r) {
        return r != null && r.getVariables() != null ? r.getVariables() : Map.of();
    }
}
