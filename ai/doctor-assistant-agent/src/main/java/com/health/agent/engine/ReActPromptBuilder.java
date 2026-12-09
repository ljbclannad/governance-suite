package com.health.agent.engine;

import com.alibaba.fastjson2.JSON;
import com.health.agent.dto.agent.AgentExecutionCommand;
import com.health.agent.dto.patient.MemorySnapshot;
import com.health.agent.dto.patient.TaskType;
import com.health.agent.engine.subagent.AgentSubAgent;
import com.health.agent.model.AgentContext;
import com.health.agent.model.ContextEntry;
import com.health.agent.model.Message;
import com.health.agent.model.Step;
import com.health.agent.scene.doctor.prompt.DoctorScenePromptTemplate;
import com.health.agent.tool.Tool;
import com.lx.governance.agentplatform.model.*;
import com.lx.governance.agentplatform.runtime.PromptRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Component
public class ReActPromptBuilder implements AgentPromptProvider {
    public static final String DOCTOR_SCENE = "doctor-weight-management";
    public static final String DOCTOR_AGENT = "doctor-assistant-agent";
    public static final String DEFAULT_PROMPT_VERSION = "doctor-react-prompt-v2";

    @Autowired private DoctorScenePromptTemplate doctorScenePromptTemplate = new DoctorScenePromptTemplate();
    @Autowired(required = false) private PromptRegistry promptRegistry;

    public String buildSystemPrompt(List<Tool> availableTools) {
        return doctorScenePromptTemplate.buildSystemPrompt(doctorScenePromptTemplate.fromTools(availableTools));
    }

    public String buildSubAgentSystemPrompt(AgentSubAgent subAgent, List<Tool> availableTools) {
        return doctorScenePromptTemplate.buildSubAgentSystemPrompt(subAgent, doctorScenePromptTemplate.fromTools(availableTools));
    }

    @Override
    public String buildSubAgentSystemPromptFromCatalog(AgentSubAgent subAgent, List<ToolDescriptor> availableTools) {
        return renderSubAgentSystemPromptFromCatalog(subAgent, availableTools).getContent();
    }

    @Override
    public RenderedPrompt renderSubAgentSystemPromptFromCatalog(AgentSubAgent subAgent, List<ToolDescriptor> availableTools) {
        return renderPrompt(PromptTemplateType.SUB_AGENT_SYSTEM,
                PromptRenderRequest.builder().variable("subAgent", subAgent).variable("availableTools", availableTools).build(),
                () -> doctorScenePromptTemplate.buildSubAgentSystemPrompt(subAgent, availableTools));
    }

    public String buildSystemPromptFromCatalog(List<ToolDescriptor> availableTools) {
        return promptRegistry != null
                ? promptRegistry.renderActive(DOCTOR_SCENE, DOCTOR_AGENT, PromptTemplateType.SYSTEM,
                        PromptRenderRequest.builder().variable("availableTools", availableTools).build()).getContent()
                : doctorScenePromptTemplate.buildSystemPrompt(availableTools);
    }

    public String buildUserPrompt(String goal, String customerId) {
        return "Goal: %s\nPatient ID: %s\n\n请开始分析，并严格遵守 JSON 协议。\n".formatted(goal, customerId);
    }

    public String buildUserPrompt(AgentExecutionCommand cmd) {
        if (cmd == null) return buildUserPrompt(null, null);
        StringBuilder sb = new StringBuilder();
        sb.append("Goal: ").append(def(cmd.getGoal())).append('\n')
                .append("Patient ID: ").append(def(cmd.getCustomerId())).append('\n')
                .append("Doctor ID: ").append(def(cmd.getDoctorId())).append('\n');
        if (cmd.getTaskType() != null) sb.append("Task Type: ").append(cmd.getTaskType().name()).append('\n');
        if (hasText(cmd.getConversationId())) sb.append("Conversation ID: ").append(cmd.getConversationId()).append('\n');
        if (hasText(cmd.getCorrelationId())) sb.append("Correlation ID: ").append(cmd.getCorrelationId()).append('\n');
        appendSection(sb, "Task-specific Analysis Focus", taskTypeGuidance(cmd.getTaskType()));
        sb.append("\n请优先利用已提供的患者上下文完成分析，只在缺少关键事实时再调用工具。\n请开始分析，并严格遵守 JSON 协议。\n");
        return sb.toString().trim();
    }

    public String buildProtocolRepairPrompt(String errorMessage) {
        return renderProtocolRepairPrompt(errorMessage).getContent();
    }

    @Override
    public RenderedPrompt renderProtocolRepairPrompt(String errorMessage) {
        return renderPrompt(PromptTemplateType.PROTOCOL_REPAIR,
                PromptRenderRequest.builder().variable("errorMessage", errorMessage).build(),
                () -> """
                        你刚才的响应不符合协议，错误是：%s

                        请立即重新输出，并且：
                        1. 只输出一个合法 JSON 对象
                        2. protocolVersion 必须为 "v1"
                        3. 不要输出 Markdown 代码块
                        4. 不要解释错误，不要附加多余文本
                        """.formatted(errorMessage));
    }

    private RenderedPrompt renderPrompt(PromptTemplateType type, PromptRenderRequest req, Supplier<String> fallback) {
        if (promptRegistry != null) {
            var r = promptRegistry.renderActive(DOCTOR_SCENE, DOCTOR_AGENT, type, req);
            return RenderedPrompt.builder().descriptor(r.getDescriptor()).content(r.getContent()).build();
        }
        return RenderedPrompt.builder().descriptor(currentPromptDescriptor(type)).content(fallback.get()).build();
    }

    public String buildContextPromptSection(AgentContext ctx) {
        if (promptRegistry != null) {
            try {
                return promptRegistry.renderActive(DOCTOR_SCENE, DOCTOR_AGENT, PromptTemplateType.CONTEXT_SECTION,
                        PromptRenderRequest.builder().variable("context", ctx).build()).getContent();
            } catch (IllegalArgumentException ignore) {}
        }
        if (ctx == null) return "当前无已缓存状态。";
        if (!(slot(ctx, "patient_task_request") instanceof Map<?, ?>) && slot(ctx, "patient_message") == null) {
            return ctx.toPromptSection();
        }
        StringBuilder sb = new StringBuilder();
        Object pm = slot(ctx, "patient_message");
        Object pText = pm instanceof Map<?, ?> m ? m.get("content") : pm;
        appendSection(sb, "Current Patient Message", pText == null ? null : JSON.toJSONString(String.valueOf(pText)));
        appendSection(sb, "Upstream Routing Decision", summarizeRoutingDecision(ctx));
        Object sc = slot(ctx, "session_context");
        appendSection(sb, "Session Context Summary", sc instanceof Map<?, ?> m ? summarizeSession(m) : summarizeObj(sc, 220));
        Object prof = slot(ctx, "patient_profile") != null ? slot(ctx, "patient_profile") : slot(ctx, "profile_snapshot");
        appendSection(sb, "Patient Profile Facts", prof instanceof Map<?, ?> m ? summarizeProfile(m) : summarizeObj(prof, 420));
        Object chat = slot(ctx, "chat_history");
        if (chat == null) chat = memoryItems(ctx, "shortTermMemories");
        appendSection(sb, "Short-term Memory", chat instanceof List<?> l ? summarizeList(l, 4, 140) : summarizeObj(chat, 560));
        appendSection(sb, "Long-term Memory", summarizeList(memoryItems(ctx, "longTermMemories"), 3, 110));
        List<String> risk = new ArrayList<>();
        addLine(risk, "plateau", slot(ctx, "plateau_assessment"), 180);
        addLine(risk, "adherence", slot(ctx, "adherence_analysis"), 180);
        addLine(risk, "trend", slot(ctx, "weight_trend_analysis"), 180);
        appendSection(sb, "Current Known Risk", risk.isEmpty() ? null : String.join("\n", risk));
        List<String> hi = new ArrayList<>();
        Object signals = slot(ctx, "recent_follow_up_signals");
        if (!Objects.equals(signals, chat) && (pText == null || !List.of(pText).equals(signals))) addLine(hi, "recent_follow_up_signals", signals, 180);
        addLine(hi, "last_tool_result", slot(ctx, "last_tool_result"), 180);
        addLine(hi, "health_knowledge", slot(ctx, "health_knowledge"), 160);
        appendSection(sb, "Working Memory Highlights", String.join("\n", hi));
        String structured = sb.toString().trim();
        return structured.isBlank() ? ctx.toPromptSection() : structured;
    }

    public List<Message> buildHistoryMessages(List<Step> history) {
        List<Message> messages = new ArrayList<>();
        StringBuilder assistant = new StringBuilder();
        for (Step step : history) {
            switch (step.getType()) {
                case THOUGHT -> assistant.append("{\"protocolVersion\":\"v1\",\"thinking\":")
                        .append(JSON.toJSONString(step.getContent())).append(",");
                case ACTION -> {
                    assistant.append("\"finished\":false,\"action\":").append(JSON.toJSONString(step.getAction())).append("}");
                    messages.add(Message.assistant(assistant.toString()));
                    assistant = new StringBuilder();
                }
                case OBSERVATION -> messages.add(Message.user(ReActPromptHistory.OBSERVATION_PREFIX + step.getContent()));
            }
        }
        return messages;
    }

    @Override
    public String currentPromptVersion(PromptTemplateType type) {
        return promptRegistry == null ? DEFAULT_PROMPT_VERSION
                : promptRegistry.findActiveVersion(DOCTOR_SCENE, DOCTOR_AGENT, type).orElse(DEFAULT_PROMPT_VERSION);
    }

    @Override
    public PromptTemplateDescriptor currentPromptDescriptor(PromptTemplateType type) {
        return PromptTemplateDescriptor.builder().scene(DOCTOR_SCENE).agentId(DOCTOR_AGENT)
                .type(type).version(currentPromptVersion(type)).description("Doctor prompt template").build();
    }

    private void appendSection(StringBuilder sb, String title, String content) {
        if (hasText(content)) sb.append('\n').append(title).append(":\n").append(content).append('\n');
    }

    private String summarizeProfile(Map<?, ?> m) {
        if (m == null || m.isEmpty()) return null;
        List<String> lines = new ArrayList<>();
        addLine(lines, "basicInfo", m.get("basicInfo"), 120); addLine(lines, "healthProfile", m.get("healthProfile"), 160);
        addLine(lines, "behaviorPreferences", m.get("behaviorPreferences"), 160); addLine(lines, "medicalHistory", m.get("medicalHistory"), 120);
        return lines.isEmpty() ? summarizeMap(m, 6) : String.join("\n", lines);
    }

    private String summarizeSession(Map<?, ?> m) {
        if (m == null || m.isEmpty()) return null;
        List<String> lines = new ArrayList<>();
        addLine(lines, "topic", m.get("currentTopic"), 80); addLine(lines, "intent", m.get("userIntent"), 80);
        addLine(lines, "phase", m.get("conversationPhase"), 60); addLine(lines, "pendingQuestions", m.get("pendingQuestions"), 120);
        addLine(lines, "mentionedEntities", m.get("mentionedEntities"), 120); addLine(lines, "recentSummaries", m.get("recentSummaries"), 160);
        return lines.isEmpty() ? summarizeMap(m, 6) : String.join("\n", lines);
    }

    private String summarizeRoutingDecision(AgentContext ctx) {
        List<String> parts = new ArrayList<>();
        if (slot(ctx, "patient_task_request") instanceof Map<?, ?> tm && tm.get("source") != null) parts.add("source: " + tm.get("source"));
        Object td = slot(ctx, "trigger_decision");
        if (td instanceof Map<?, ?> m && !m.isEmpty()) {
            List<String> lines = new ArrayList<>();
            Object sum = m.get("summary") != null ? m.get("summary") : m.get("reason");
            addLine(lines, "summary", sum != null ? String.valueOf(sum) : null, 120);
            if (m.get("reasons") instanceof Collection<?> c) addLine(lines, "reasons", c.stream().limit(5).map(String::valueOf).collect(Collectors.joining(" | ")), 180);
            addLine(lines, "route", m.get("route"), 60); addLine(lines, "taskType", m.get("taskType"), 60);
            if (!lines.isEmpty()) parts.add(String.join("\n", lines));
        } else {
            String s = summarizeObj(td, 260);
            if (hasText(s)) parts.add(s);
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    private List<?> memoryItems(AgentContext ctx, String field) {
        Object ms = slot(ctx, "memory_snapshot");
        if (ms instanceof MemorySnapshot snap) return "shortTermMemories".equals(field) ? snap.getShortTermMemories() : snap.getLongTermMemories();
        return (ms instanceof Map<?, ?> m && m.get(field) instanceof List<?> l) ? l : null;
    }

    private Object slot(AgentContext ctx, String key) {
        ContextEntry e = ctx != null && ctx.getSlots() != null && key != null ? ctx.getSlots().get(key) : null;
        return e != null ? e.getValue() : null;
    }

    private String summarizeMap(Map<?, ?> m, int max) {
        return m == null || m.isEmpty() ? null : m.entrySet().stream().limit(Math.max(1, max))
                .map(e -> e.getKey() + ": " + abbr(String.valueOf(e.getValue()), 80)).collect(Collectors.joining("\n"));
    }

    private String summarizeList(List<?> list, int maxItems, int maxChars) {
        return list == null || list.isEmpty() ? null : list.stream().limit(Math.max(1, maxItems))
                .map(v -> "- " + abbr(String.valueOf(v), maxChars)).collect(Collectors.joining("\n"));
    }

    private String summarizeObj(Object val, int maxChars) {
        if (val == null) return null;
        if (val instanceof String s) return abbr(s, maxChars);
        if (val instanceof Map<?, ?> m) {
            return m.entrySet().stream().limit(6)
                    .map(e -> e.getKey() + ": " + abbr(String.valueOf(e.getValue()), Math.max(24, maxChars / 3)))
                    .collect(Collectors.joining("\n"));
        }
        return val instanceof List<?> l ? summarizeList(l, 4, Math.max(32, maxChars / 3)) : abbr(String.valueOf(val), maxChars);
    }

    private void addLine(List<String> lines, String label, Object val, int maxChars) {
        if (val == null) return;
        String sum = val instanceof String s ? abbr(s, maxChars) : summarizeObj(val, maxChars);
        if (hasText(sum)) lines.add(label + ": " + sum);
    }

    private String taskTypeGuidance(TaskType taskType) {
        if (taskType == null) return "优先明确当前患者任务的目标、已知事实、证据缺口和下一步建议。";
        return switch (taskType) {
            case PATIENT_FOLLOW_UP_ANALYSIS ->
                    "你的首要目标是判断患者当前反馈是否提示随访阶段的趋势变化或平台期风险。\n请优先利用已有体重、执行情况和历史记忆，总结：\n1. 当前最重要的趋势判断\n2. 支撑该判断的证据\n3. 仍需补充的关键信息\n4. 面向下一轮随访的建议动作";
            case RISK_STRATIFICATION_AND_ESCALATION ->
                    "你的首要目标是识别风险等级，并判断是否需要尽快转人工或线下就医。\n请优先关注急症信号、恶化趋势、药物风险和证据充分性，总结：\n1. 当前风险等级\n2. 是否需要人工复核或升级处置\n3. 触发风险判断的核心依据\n4. 当前阶段最保守的下一步建议";
            case NEXT_FOLLOW_UP_ACTION_RECOMMENDATION ->
                    "你的首要目标是给出下一步随访动作建议，而不是重新泛化分析全部病情。\n请优先输出：\n1. 最值得先做的1到3个后续动作\n2. 这些动作对应要补的关键信息\n3. 是否需要医生进一步确认\n4. 哪些建议可以先作为患者教育或观察项";
            case NONE -> "当前任务类型未明确，请先澄清目标并保持保守分析。";
        };
    }

    private String abbr(String t, int max) { int l = Math.max(16, max); return t == null ? "" : (t.length() <= l ? t : t.substring(0, l) + "..."); }
    private static boolean hasText(String s) { return s != null && !s.isBlank(); }
    private static String def(String s) { return hasText(s) ? s : "N/A"; }
}
