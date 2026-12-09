package com.health.agent.engine.subagent;

import com.health.agent.dto.patient.TaskType;
import com.health.agent.model.AgentContext;
import com.health.agent.model.ContextEntry;
import com.lx.governance.agentplatform.model.*;
import com.lx.governance.agentplatform.registry.AgentRegistry;
import com.lx.governance.agentplatform.runtime.AgentSelector;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

@Component
public class SubAgentCoordinator implements AgentSelector {
    public static final String CAPABILITY_DATA_COLLECTION = "patient-data-collection";
    public static final String CAPABILITY_WEIGHT_ANALYSIS = "weight-analysis";
    public static final String CAPABILITY_CARE_PLANNING = "care-planning";
    public static final String CAPABILITY_RISK_TRIAGE = "risk-triage";

    private final AgentRegistry agentRegistry;
    private final Map<String, AgentSubAgent> subAgentsById = new LinkedHashMap<>();

    public SubAgentCoordinator(AgentRegistry agentRegistry, List<AgentSubAgent> subAgents) {
        this.agentRegistry = agentRegistry;
        if (subAgents != null) {
            for (AgentSubAgent sa : subAgents) if (sa != null) subAgentsById.put(sa.agentId(), sa);
        }
    }

    public AgentSubAgent select(String goal, AgentContext context) {
        return requiredSubAgent(select(buildSelectionRequest(goal, context)).primaryAgentId());
    }

    public AgentSelectionDecision selectDecision(String goal, AgentContext context) {
        return select(buildSelectionRequest(goal, context));
    }

    @Override
    public AgentSelectionDecision select(AgentSelectionRequest req) {
        TaskType taskType = resolveTaskType(req != null ? req.getTaskType() : null);
        Set<String> risks = req != null ? req.getRiskSignals() : Set.of();
        Set<String> slots = req != null ? req.getContextSlots() : Set.of();
        Map<String, Object> rollout = req != null ? req.getRolloutConfig() : Map.of();
        AgentAccessContext access = req != null ? req.getAccessContext() : null;
        Set<String> tools = req != null ? req.getAvailableTools() : Set.of();
        String goal = req != null ? req.getGoal() : null;

        boolean parallel = rollout != null && Boolean.parseBoolean(String.valueOf(rollout.getOrDefault("parallelRiskReview", "false")))
                && taskType == TaskType.RISK_STRATIFICATION_AND_ESCALATION
                && risks != null && !risks.isEmpty() && !hasAnySlot(slots, "patient_profile", "weight_history");
        if (parallel) {
            return AgentSelectionDecision.builder().mode(AgentSelectionMode.PARALLEL)
                    .selectedAgentIds(List.of(
                            resolveAgentId(CAPABILITY_RISK_TRIAGE, taskType, access, tools),
                            resolveAgentId(CAPABILITY_DATA_COLLECTION, taskType, access, tools)))
                    .reasons(List.of("taskType=" + taskType, "riskSignals=" + risks, "rollout=parallel")).build();
        }
        if (shouldTriage(goal, slots, taskType, risks)) {
            return single(CAPABILITY_RISK_TRIAGE, taskType, access, tools, "risk triage required");
        }
        if (shouldCollect(goal, slots, taskType)) {
            return single(CAPABILITY_DATA_COLLECTION, taskType, access, tools, "context hydration required");
        }
        if (shouldAnalyze(goal, slots, taskType)) {
            return single(CAPABILITY_WEIGHT_ANALYSIS, taskType, access, tools, "analysis slots missing");
        }
        return single(CAPABILITY_CARE_PLANNING, taskType, access, tools, "planning stage ready");
    }

    private AgentSelectionDecision single(String capability, TaskType taskType, AgentAccessContext access,
                                          Set<String> tools, String reason) {
        return AgentSelectionDecision.builder().mode(AgentSelectionMode.SERIAL)
                .selectedAgentIds(List.of(resolveAgentId(capability, taskType, access, tools)))
                .reasons(List.of("capability=" + capability, "taskType=" + taskType, reason)).build();
    }

    private boolean shouldCollect(String goal, Set<String> slots, TaskType taskType) {
        if (slots == null || slots.isEmpty()) return true;
        boolean hasProfile = hasAnySlot(slots, "patient_profile", "profile_snapshot");
        boolean hasWeight = hasAnySlot(slots, "weight_history");
        boolean hasMem = hasAnySlot(slots, "memory_snapshot", "chat_history", "recent_follow_up_signals");
        boolean hasSession = hasAnySlot(slots, "session_context", "trigger_decision", "patient_message");
        boolean hasAnalysis = hasAnySlot(slots, "plateau_assessment", "adherence_analysis", "weight_trend_analysis");
        if (!hasProfile && !hasWeight && !hasSession && !hasMem && !hasAnalysis) return true;
        if (!hasWeight && !hasMem && !hasAnalysis) return true;
        if ((taskType == TaskType.RISK_STRATIFICATION_AND_ESCALATION || taskType == TaskType.NEXT_FOLLOW_UP_ACTION_RECOMMENDATION)
                && (!hasProfile || (!hasMem && !hasSession))) return true;
        return containsAny(goal, "依从", "饮食", "运动", "聊天", "情绪")
                && !hasAnySlot(slots, "chat_history", "memory_snapshot", "recent_follow_up_signals") && !hasAnalysis;
    }

    private boolean shouldTriage(String goal, Set<String> slots, TaskType taskType, Set<String> risks) {
        boolean riskTask = taskType == TaskType.RISK_STRATIFICATION_AND_ESCALATION;
        boolean riskGoal = containsAny(goal, "风险", "红旗", "急诊", "紧急", "恶化", "加重", "胸痛", "呼吸困难",
                "晕厥", "便血", "呕血", "轻生", "自杀", "焦虑", "抑郁", "失眠", "停药", "漏服", "药物");
        boolean hasSignals = hasAnySlot(slots, "patient_message", "chat_history", "session_context", "trigger_decision", "memory_snapshot");
        boolean triageDone = hasAnySlot(slots, "red_flag_triage", "follow_up_urgency_assessment",
                "mental_health_risk_screen", "medication_adherence_analysis");
        boolean hasRisks = risks != null && !risks.isEmpty();
        return (riskTask || riskGoal || hasRisks) && (hasSignals || riskGoal || hasRisks) && !triageDone;
    }

    private boolean shouldAnalyze(String goal, Set<String> slots, TaskType taskType) {
        if (slots == null || slots.isEmpty()) return false;
        boolean hasPlateau = slots.contains("plateau_assessment"), hasAdherence = slots.contains("adherence_analysis"),
                hasTrend = slots.contains("weight_trend_analysis");
        boolean hasWeights = hasAnySlot(slots, "weight_history", "memory_snapshot", "recent_follow_up_signals");
        boolean hasConv = hasAnySlot(slots, "chat_history", "session_context", "patient_message");
        if (containsAny(goal, "平台", "停滞", "不下降", "plateau") && hasWeights && !hasPlateau) return true;
        if (containsAny(goal, "依从", "饮食", "运动", "坚持") && (hasConv || hasWeights) && !hasAdherence) return true;
        if (taskType == TaskType.PATIENT_FOLLOW_UP_ANALYSIS) return hasWeights && (!hasTrend || !hasPlateau || !hasAdherence);
        if (taskType == TaskType.RISK_STRATIFICATION_AND_ESCALATION) {
            return hasConv && (hasWeights || hasAnySlot(slots, "trigger_decision")) && (!hasAdherence || !hasTrend);
        }
        return !hasTrend && hasAnySlot(slots, "weight_history", "recent_follow_up_signals");
    }

    private AgentSelectionRequest buildSelectionRequest(String goal, AgentContext ctx) {
        Map<String, Object> sc = slotMap(ctx, "session_context"), req = slotMap(ctx, "patient_task_request");
        String taskTypeStr = req != null && req.get("taskType") != null ? String.valueOf(req.get("taskType")) : TaskType.NONE.name();
        TaskType taskType = resolveTaskType(taskTypeStr);
        AgentAccessContext access = AgentAccessContext.builder()
                .groupId(firstText(sc != null ? sc.get("groupId") : null, req != null ? req.get("groupId") : null))
                .userId(firstText(ctx != null ? ctx.getCustomerId() : null, sc != null ? sc.get("customerId") : null,
                        req != null ? req.get("customerId") : null))
                .tenantId(firstText(sc != null ? sc.get("tenantId") : null, req != null ? req.get("tenantId") : null))
                .build();
        Set<String> slots = ctx != null && ctx.getSlots() != null ? new LinkedHashSet<>(ctx.getSlots().keySet()) : Set.of();
        Set<String> risks = new LinkedHashSet<>();
        if (containsAny(goal, "风险", "胸痛", "呼吸困难", "焦虑", "抑郁", "停药", "漏服")) risks.add("goal-risk-signal");
        String slotText = riskText(ctx);
        if (containsAny(slotText, "风险", "胸痛", "呼吸困难", "焦虑", "抑郁", "停药", "漏服", "轻生", "恶化")) risks.add("context-risk-signal");
        Map<String, Object> rollout = new LinkedHashMap<>();
        putRollout(rollout, sc);
        putRollout(rollout, req);
        return AgentSelectionRequest.builder().goal(goal).taskType(taskType.name()).accessContext(access)
                .contextSlots(slots).riskSignals(risks).rolloutConfig(rollout)
                .availableTools(readAvailableTools(ctx, access)).build();
    }

    private String riskText(AgentContext ctx) {
        if (ctx == null || ctx.getSlots() == null || ctx.getSlots().isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String key : List.of("patient_message", "chat_history", "trigger_decision")) {
            ContextEntry e = ctx.getSlots().get(key);
            if (e != null && e.getValue() != null) sb.append(e.getValue()).append(' ');
        }
        return sb.toString();
    }

    private void putRollout(Map<String, Object> out, Map<String, Object> src) {
        if (src != null && src.get("selectorRollout") instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
        }
    }

    private Set<String> readAvailableTools(AgentContext ctx, AgentAccessContext access) {
        ContextEntry entry = ctx != null && ctx.getSlots() != null ? ctx.getSlots().get("available_tools") : null;
        if (entry != null && entry.getValue() instanceof Collection<?> col) {
            Set<String> tools = col.stream().filter(Objects::nonNull).map(String::valueOf)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (!tools.isEmpty()) return tools;
        }
        return agentRegistry.listVisible(access).stream().map(AgentDefinition::getAllowedTools)
                .filter(Objects::nonNull).flatMap(Collection::stream).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private String resolveAgentId(String capability, TaskType taskType, AgentAccessContext access, Set<String> availableTools) {
        return agentRegistry.listVisible(access).stream()
                .filter(d -> d != null && d.getCapabilities() != null && d.getCapabilities().contains(capability))
                .filter(d -> d.getSupportedTaskTypes() == null || d.getSupportedTaskTypes().isEmpty()
                        || taskType == null || taskType == TaskType.NONE || d.getSupportedTaskTypes().contains(taskType.name()))
                .filter(d -> d.getAllowedTools() == null || d.getAllowedTools().isEmpty()
                        || availableTools == null || availableTools.isEmpty() || d.getAllowedTools().stream().allMatch(availableTools::contains))
                .filter(d -> d.getStatus() == AgentStatus.ENABLED)
                .findFirst().map(AgentDefinition::getAgentId)
                .orElseThrow(() -> new IllegalStateException("No registered agent found for capability=" + capability + ", taskType=" + taskType));
    }

    List<String> registeredSubAgentNames() {
        return subAgentsById.values().stream().filter(Objects::nonNull).map(AgentSubAgent::name).toList();
    }

    public AgentSubAgent requiredSubAgent(String agentId) {
        AgentSubAgent sa = subAgentsById.get(agentId);
        if (sa == null) throw new IllegalStateException("SubAgent bean not registered for agentId: " + agentId);
        return sa;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> slotMap(AgentContext ctx, String key) {
        ContextEntry e = ctx != null && ctx.getSlots() != null ? ctx.getSlots().get(key) : null;
        return e != null && e.getValue() instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    private TaskType resolveTaskType(String value) {
        if (value == null || value.isBlank()) return TaskType.NONE;
        try { return TaskType.valueOf(value); } catch (IllegalArgumentException ignore) { return TaskType.NONE; }
    }

    private static boolean containsAny(String text, String... keys) {
        return text != null && !text.isBlank() && Arrays.stream(keys).anyMatch(text::contains);
    }

    private static boolean hasAnySlot(Set<String> slots, String... candidates) {
        return slots != null && !slots.isEmpty() && candidates != null && Arrays.stream(candidates).anyMatch(slots::contains);
    }

    private static String firstText(Object... candidates) {
        if (candidates == null) return null;
        for (Object c : candidates) if (c instanceof String s && !s.isBlank()) return s;
        return null;
    }
}
