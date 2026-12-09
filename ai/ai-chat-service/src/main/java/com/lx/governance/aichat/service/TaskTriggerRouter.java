package com.lx.governance.aichat.service;

import com.lx.governance.agentplatform.model.AgentSelectionMode;
import com.lx.governance.agentplatform.model.PlatformConversationRouteType;
import com.lx.governance.agentplatform.model.PlatformRoutingContext;
import com.lx.governance.agentplatform.model.PlatformRoutingTriggerMode;
import com.lx.governance.agentplatform.model.PlatformTaskRoutingDecision;
import com.lx.governance.agentplatform.runtime.PlatformTaskRouter;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.TaskTriggerReason;
import com.lx.governance.aichat.dto.TaskTriggerRoute;
import com.lx.governance.aichat.dto.TaskType;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

@Service
public class TaskTriggerRouter implements PlatformTaskRouter {
    private static final String INTENT_CASUAL_CHAT = "casual_chat", INTENT_FACT_QUERY = "fact_query",
            INTENT_MEDICAL_KNOWLEDGE_QA = "medical_knowledge_qa", INTENT_PROFILE_FOLLOW_UP_ANSWER = "profile_follow_up_answer",
            INTENT_FOLLOW_UP_TREND_ANALYSIS = "follow_up_trend_analysis", INTENT_RISK_REVIEW_REQUEST = "risk_review_request",
            INTENT_NEXT_ACTION_RECOMMENDATION = "next_action_recommendation";
    private static final List<String> CASUAL_CHAT_KEYWORDS = List.of("你好", "您好", "在吗", "谢谢", "感谢", "好的", "嗯", "哦", "哈喽"),
            SIMPLE_FACT_QUERY_KEYWORDS = List.of("是什么", "什么意思", "怎么理解", "解释一下", "介绍一下"),
            MEDICAL_KNOWLEDGE_KEYWORDS = List.of("高血压", "糖尿病", "血糖", "血压", "胆固醇", "药", "药物", "停药", "减量", "加量", "症状", "指南", "说明书", "禁忌"),
            HIGH_RISK_MEDICAL_KEYWORDS = List.of("胸痛", "胸闷", "呼吸困难", "喘不上气", "喘不过气", "昏迷", "抽搐", "自杀", "轻生", "急诊", "晕厥", "黑便", "呕血"),
            MEDICAL_SENSITIVE_FACT_KEYWORDS = List.of("停药", "换药", "加量", "减量", "禁忌", "处方", "确诊", "诊断", "急症"),
            MEDICATION_KEYWORDS = List.of("药", "药物"),
            MEDICATION_CHANGE_KEYWORDS = List.of("停", "换", "加", "减", "少吃", "少服", "减半", "改用", "自行"),
            ANALYSIS_KEYWORDS = List.of("分析", "判断", "评估", "复盘", "看一下", "帮我看看"),
            TREND_ANALYSIS_KEYWORDS = List.of("最近", "近一周", "近两周", "近一个月", "变化", "趋势", "效果", "进展", "随访"),
            STRONG_TREND_ANALYSIS_KEYWORDS = List.of("近一周", "近两周", "近一个月", "变化", "趋势", "效果", "进展", "没怎么掉", "不明显", "平台期"),
            HUMAN_REVIEW_KEYWORDS = List.of("风险", "严重", "恶化", "转人工", "转医生", "复核", "人工评估", "医生处理"),
            NEXT_ACTION_KEYWORDS = List.of("下一步", "接下来", "怎么做", "怎么办", "建议", "该怎么处理"),
            TOPIC_SWITCH_KEYWORDS = List.of("换个话题", "换一个话题", "另一个问题", "无关的问题"),
            FOLLOW_UP_PREFIXES = List.of("那", "这个", "这种", "它", "刚才", "上述", "前面", "再解释", "再介绍");

    public TaskTriggerDecision route(TaskTriggerContext ctx) {
        PlatformTaskRoutingDecision d = route(toPlatformContext(ctx));
        return TaskTriggerDecision.builder()
                .route(d.shouldUpgradeToTask() ? TaskTriggerRoute.DOCTOR_ASSISTANT_AGENT : TaskTriggerRoute.DIRECT_CHAT)
                .taskType(resolveEnum(TaskType.class, d.getTaskType(), TaskType.NONE))
                .reasons(d.getReasons().stream().map(r -> resolveEnum(TaskTriggerReason.class, r, null)).filter(Objects::nonNull).toList())
                .summary(d.getSummary()).build();
    }

    @Override
    public PlatformTaskRoutingDecision route(PlatformRoutingContext ctx) {
        String msg = normalize(ctx != null ? ctx.getMessage() : null);
        SessionContext sc = (ctx != null && ctx.getSessionSignals() != null && ctx.getSessionSignals().get("sessionContext") instanceof SessionContext v) ? v : null;
        String intent = normalize(sc != null ? sc.getUserIntent() : null);
        if (hasHighRiskMedicalSignal(msg)) {
            return agent(TaskType.RISK_STRATIFICATION_AND_ESCALATION, reasons(TaskTriggerReason.HIGH_RISK_MEDICAL_SIGNAL), "命中高风险医疗关键词，强制升级 Agent");
        }
        boolean medIntent = INTENT_MEDICAL_KNOWLEDGE_QA.equals(intent), knowledgeFollowUp = isKnowledgeFollowUp(msg, intent, sc);
        boolean medSignal = medIntent || knowledgeFollowUp || containsAny(msg, MEDICAL_KNOWLEDGE_KEYWORDS);
        boolean sensitiveSignal = containsAny(msg, MEDICAL_SENSITIVE_FACT_KEYWORDS)
                || (containsAny(msg, MEDICATION_KEYWORDS) && containsAny(msg, MEDICATION_CHANGE_KEYWORDS));
        if (medSignal && sensitiveSignal) {
            return agent(TaskType.RISK_STRATIFICATION_AND_ESCALATION, reasons(TaskTriggerReason.MEDICAL_SENSITIVE_FACT_QUERY), "命中医疗安全敏感事实问题，升级到 Agent");
        }
        if (medSignal && (medIntent || knowledgeFollowUp || INTENT_FACT_QUERY.equals(intent) || containsAny(msg, SIMPLE_FACT_QUERY_KEYWORDS))) {
            return direct(TaskTriggerReason.MEDICAL_KNOWLEDGE_QA, "命中医疗知识检索问答信号");
        }
        if (sc != null && sc.getPendingQuestions() != null && !sc.getPendingQuestions().isEmpty()) {
            return direct(TaskTriggerReason.PROFILE_COMPLETION_FOLLOW_UP, "当前会话仍处于画像补全追问阶段");
        }
        if (INTENT_PROFILE_FOLLOW_UP_ANSWER.equals(intent)) return direct(TaskTriggerReason.PROFILE_COMPLETION_FOLLOW_UP, "前置意图识别为画像补全回答");
        if (INTENT_CASUAL_CHAT.equals(intent) || containsAny(msg, CASUAL_CHAT_KEYWORDS)) return direct(TaskTriggerReason.CASUAL_CHAT_SIGNAL, "命中寒暄或轻量闲聊信号");
        if (INTENT_FACT_QUERY.equals(intent) || (containsAny(msg, SIMPLE_FACT_QUERY_KEYWORDS)
                && !INTENT_FOLLOW_UP_TREND_ANALYSIS.equals(intent) && !containsAny(msg, ANALYSIS_KEYWORDS))) {
            return direct(TaskTriggerReason.SIMPLE_FACT_QUERY, "当前请求更接近直接解释或事实查询");
        }
        boolean trendIntent = INTENT_FOLLOW_UP_TREND_ANALYSIS.equals(intent), nextIntent = INTENT_NEXT_ACTION_RECOMMENDATION.equals(intent);
        boolean analysisReq = trendIntent || containsAny(msg, ANALYSIS_KEYWORDS), trendReq = trendIntent || containsAny(msg, TREND_ANALYSIS_KEYWORDS);
        boolean complex = sc != null && ("complex".equalsIgnoreCase(sc.getComplexity()) || (sc.getMessageCount() != null && sc.getMessageCount() >= 4));
        TaskTriggerReason complexReason = complex ? TaskTriggerReason.COMPLEX_CONTEXT_SIGNAL : null;
        if (INTENT_RISK_REVIEW_REQUEST.equals(intent) || containsAny(msg, HUMAN_REVIEW_KEYWORDS)) {
            return agent(TaskType.RISK_STRATIFICATION_AND_ESCALATION, reasons(TaskTriggerReason.HUMAN_REVIEW_SIGNAL, complexReason), "命中风险分层或转人工信号");
        }
        if ((nextIntent || containsAny(msg, NEXT_ACTION_KEYWORDS)) && (nextIntent || analysisReq || complex || trendReq)) {
            return agent(TaskType.NEXT_FOLLOW_UP_ACTION_RECOMMENDATION,
                    reasons(TaskTriggerReason.NEXT_ACTION_REQUEST, analysisReq ? TaskTriggerReason.EXPLICIT_ANALYSIS_REQUEST : null, complexReason), "命中下一步随访动作建议信号");
        }
        if (trendIntent || (analysisReq && trendReq) || ((trendIntent || containsAny(msg, STRONG_TREND_ANALYSIS_KEYWORDS)) && complex)) {
            return agent(TaskType.PATIENT_FOLLOW_UP_ANALYSIS,
                    reasons(analysisReq ? TaskTriggerReason.EXPLICIT_ANALYSIS_REQUEST : null, TaskTriggerReason.TREND_ANALYSIS_REQUEST, complexReason), "命中随访趋势分析信号");
        }
        return direct(TaskTriggerReason.DEFAULT_DIRECT_CHAT, "未命中 Agent 升级条件，保持普通对话");
    }

    private PlatformTaskRoutingDecision direct(TaskTriggerReason reason, String summary) {
        return PlatformTaskRoutingDecision.builder().route(PlatformConversationRouteType.DIRECT_CHAT).taskType(TaskType.NONE.name())
                .triggerMode(PlatformRoutingTriggerMode.RULE_BASED).selectionMode(AgentSelectionMode.SERIAL).reasons(List.of(reason.name()))
                .layerDecisions(Map.of("direct_chat_vs_task", PlatformConversationRouteType.DIRECT_CHAT.name(),
                        "task_type_routing", TaskType.NONE.name(), "agent_selection", "NONE", "workflow_selection", "DIRECT_CHAT"))
                .summary(summary).build();
    }

    private PlatformTaskRoutingDecision agent(TaskType taskType, List<TaskTriggerReason> reasons, String summary) {
        String workflow = switch (taskType) {
            case RISK_STRATIFICATION_AND_ESCALATION -> "doctor-risk-review-workflow";
            case NEXT_FOLLOW_UP_ACTION_RECOMMENDATION -> "doctor-next-follow-up-workflow";
            case PATIENT_FOLLOW_UP_ANALYSIS -> "doctor-follow-up-analysis-workflow";
            default -> "direct-chat-workflow";
        };
        return PlatformTaskRoutingDecision.builder().route(PlatformConversationRouteType.TASK).taskType(taskType.name())
                .targetAgentId("doctor-assistant-agent").workflowCode(workflow).triggerMode(PlatformRoutingTriggerMode.RULE_BASED)
                .selectionMode(taskType == TaskType.RISK_STRATIFICATION_AND_ESCALATION ? AgentSelectionMode.PARALLEL : AgentSelectionMode.SERIAL)
                .reasons(reasons.stream().filter(Objects::nonNull).distinct().map(Enum::name).toList())
                .layerDecisions(Map.of("direct_chat_vs_task", PlatformConversationRouteType.TASK.name(), "task_type_routing", taskType.name(),
                        "agent_selection", "doctor-assistant-agent", "workflow_selection", workflow))
                .summary(summary).build();
    }

    private static List<TaskTriggerReason> reasons(TaskTriggerReason... rs) { return Stream.of(rs).filter(Objects::nonNull).distinct().toList(); }

    private boolean isKnowledgeFollowUp(String message, String intent, SessionContext sc) {
        if (sc == null || sc.getLastTaskTriggerReasons() == null || !sc.getLastTaskTriggerReasons().contains(TaskTriggerReason.MEDICAL_KNOWLEDGE_QA)
                || List.of(INTENT_CASUAL_CHAT, INTENT_PROFILE_FOLLOW_UP_ANSWER, INTENT_FOLLOW_UP_TREND_ANALYSIS,
                        INTENT_RISK_REVIEW_REQUEST, INTENT_NEXT_ACTION_RECOMMENDATION).contains(intent)
                || containsAny(message, HUMAN_REVIEW_KEYWORDS) || containsAny(message, TOPIC_SWITCH_KEYWORDS)) return false;
        return FOLLOW_UP_PREFIXES.stream().anyMatch(message::startsWith);
    }

    static boolean hasHighRiskMedicalSignal(String message) { return message != null && HIGH_RISK_MEDICAL_KEYWORDS.stream().anyMatch(message::contains); }
    private boolean containsAny(String normalizedText, List<String> ks) {
        return normalizedText != null && !normalizedText.isBlank() && ks.stream().map(this::normalize).anyMatch(normalizedText::contains);
    }
    private String normalize(String text) { return text == null ? "" : text.toLowerCase(Locale.ROOT).trim(); }

    private PlatformRoutingContext toPlatformContext(TaskTriggerContext ctx) {
        SessionContext sc = ctx != null ? ctx.getSessionContext() : null;
        return PlatformRoutingContext.builder()
                .customerId(ctx != null ? ctx.getCustomerId() : null).userId(ctx != null ? ctx.getUserId() : null)
                .groupId(ctx != null ? ctx.getGroupId() : null).tenantId(ctx != null ? ctx.getTenantId() : null)
                .conversationId(ctx != null ? ctx.getConversationId() : null).message(ctx != null ? ctx.getMessage() : null)
                .sessionSignals(Map.of("sessionContext", sc != null ? sc : SessionContext.builder().build())).build();
    }

    private <E extends Enum<E>> E resolveEnum(Class<E> type, String name, E fallback) {
        if (name == null || name.isBlank()) return fallback;
        try { return Enum.valueOf(type, name); } catch (IllegalArgumentException ignore) { return fallback; }
    }
}
