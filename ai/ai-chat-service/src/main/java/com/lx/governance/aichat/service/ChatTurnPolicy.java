package com.lx.governance.aichat.service;

import com.lx.governance.agentplatform.runtime.PlatformRouteTarget;
import com.lx.governance.aichat.config.ProfileCompletionProperties;
import com.lx.governance.aichat.degradation.DegradationLevel;
import com.lx.governance.aichat.degradation.DegradationManager;
import com.lx.governance.aichat.degradation.DegradationStrategyExecutor;
import com.lx.governance.aichat.dto.ChatGenerationResult;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.dto.DiagnosisResult;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.TaskTriggerReason;
import com.lx.governance.aichat.dto.TaskTriggerRoute;
import com.lx.governance.aichat.dto.TaskType;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.evaluation.ChatEvaluationCollector;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ChatTurnPolicy {
    static final String PENDING_REPLY = "本次会话先前已提交复核。你可以问“医生看了吗”查询最新进度。如有紧急不适，请及时就医。";
    static final String FAILURE_REPLY = "本轮分析暂时无法完成，请稍后再试或直接联系医生。";
    enum Route { DIRECT, KNOWLEDGE, AGENT, PENDING, FALLBACK, ERROR }
    record Plan(Route route, TaskTriggerDecision trigger, MedicalKnowledgeQaService.QaResult answer, String reason) {
        boolean needsMemories() { return route == Route.DIRECT || route == Route.FALLBACK || route == Route.AGENT; }
    }

    private final TaskTriggerRouter router;
    private final MedicalKnowledgeQaService knowledge;
    private final AgentConversationRouteRuntime runtime;
    private final ProfileCompletionProperties completion;
    private final ProfileDiagnosisService diagnosis;
    private final FollowUpStateManager followUp;
    private final FollowUpResponseBuilder questions;
    private final DegradationManager degradation;
    private final DegradationStrategyExecutor strategy;

    TaskTriggerDecision trigger(ChatRequest request, SessionContext context) {
        context.setUserId(request.getUserId() == null || request.getUserId().isBlank() ? request.getCustomerId() : request.getUserId());
        if (request.getTenantId() != null && !request.getTenantId().isBlank()) context.setTenantId(request.getTenantId());
        return router.route(TaskTriggerContext.builder().customerId(request.getCustomerId()).userId(context.getUserId())
                .groupId(request.getGroupId()).tenantId(context.getTenantId()).conversationId(request.getConversationId())
                .message(request.getMessage()).sessionContext(context).build());
    }

    ChatResponse earlyResponse(ChatRequest request) {
        // 全链路熔断时直接返回熔断兜底应答；否则仅在同一会话命中缓存时短路
        if (degradation.getCurrentLevel() == DegradationLevel.CIRCUIT_BREAK) return strategy.getCircuitBreakResponse(request.getConversationId());
        ChatResponse cached = strategy.getCachedResponse(request.getCustomerId(), request.getMessage());
        return cached != null && request.getConversationId().equals(cached.getConversationId()) ? cached : null;
    }

    boolean loadProfile(boolean visitor, SessionContext context) {
        // 访客无个人档案，未知意图、纯寒暄或纯医学事实查询跳过画像拉取以降低延迟
        String intent = context.getUserIntent() == null ? "" : context.getUserIntent().trim();
        return !visitor && !SessionContext.UNKNOWN_INTENT.equalsIgnoreCase(intent)
                && !"casual_chat".equalsIgnoreCase(intent) && !"fact_query".equalsIgnoreCase(intent);
    }

    int memoryCount(boolean visitor) { return !visitor && degradation.isFeatureEnabled("memory") ? strategy.getMemoryRetrievalCount() : 0; }

    String profileQuestion(ChatRequest request, SessionContext context, UserProfileDTO profile, TaskTriggerDecision trigger) {
        // 已有升级任务、命中知识库、高风险信号、未知意图或功能关闭时不打断主流程做画像追问
        if (profile == null || SessionContext.UNKNOWN_INTENT.equalsIgnoreCase(context.getUserIntent())
                || !completion.isEnabled() || trigger.shouldUpgradeToAgent() || knowledge.shouldUseKnowledgeQa(trigger)
                || TaskTriggerRouter.hasHighRiskMedicalSignal(request.getMessage())) return null;
        DiagnosisResult result = diagnosis.diagnoseProfile(profile, context, request.getMessage());
        String conv = context.getConversationId();
        if (!result.isNeedsCompletion()) { followUp.markCompleted(conv); return null; }
        // 达到追问轮次/超时上限则停止追问，放行继续走主回答
        if (followUp.shouldStopFollowUp(conv)) return null;
        var prompts = diagnosis.generateFollowUpQuestions(result, completion.getFollowUp().getMaxQuestionsPerRound());
        followUp.recordFollowUp(conv, prompts, result.getMissingFields().stream().map(DiagnosisResult.MissingField::getFieldPath).toList());
        context.setPendingQuestions(prompts);
        return questions.buildFollowUpMessage(prompts, result);
    }

    Plan decide(ChatRequest request, SessionContext context, TaskTriggerDecision trigger, boolean visitor) {
        // 判定 1：若命中医护知识问答路径，优先走知识库；仅当知识库明确要求升级且非匿名阻断时转风险分级 Agent
        if (knowledge.shouldUseKnowledgeQa(trigger)) {
            var answer = knowledge.answer(request.getMessage(), context);
            if (!answer.escalateToAgent()) return new Plan(Route.KNOWLEDGE, trigger, answer, null);
            trigger = TaskTriggerDecision.builder().route(TaskTriggerRoute.DOCTOR_ASSISTANT_AGENT)
                    .taskType(TaskType.RISK_STRATIFICATION_AND_ESCALATION)
                    .reasons(List.of(TaskTriggerReason.MEDICAL_SENSITIVE_FACT_QUERY)).summary(answer.escalationReason()).build();
        }
        // 判定 2：访客或未触发 Agent 升级的场景一律走直聊（不放行给医生助手）
        if (visitor || trigger == null || !trigger.shouldUpgradeToAgent()) return new Plan(Route.DIRECT, trigger, null, null);
        // 判定 3：过 Agent 运行时门禁，区分“已有待复核任务短路 / 允许调用 Agent / 不可调用时降级直聊或报错”
        var decision = runtime.evaluateInvocation(request, context, trigger);
        if (decision.target() == PlatformRouteTarget.PENDING_REVIEW_SHORT_CIRCUIT) return new Plan(Route.PENDING, trigger, null, decision.reason());
        if (decision.invokeAgent()) return new Plan(Route.AGENT, trigger, null, decision.reason());
        return new Plan(runtime.fallbackDecision(decision.reason()).target() == PlatformRouteTarget.TERMINAL_ERROR ? Route.ERROR : Route.FALLBACK,
                trigger, null, decision.reason());
    }

    static String ensureConversationId(ChatRequest request) {
        if (request.getConversationId() == null || request.getConversationId().isBlank()) {
            request.setConversationId(UUID.randomUUID().toString());
        }
        return request.getConversationId();
    }

    static void captureSafely(ChatEvaluationCollector collector, Runnable action, Logger log, String errMsg) {
        if (collector == null) return;
        try { action.run(); } catch (RuntimeException ex) { log.warn(errMsg, ex); }
    }

    static ChatGenerationResult generationResult(String answer, String conversationId, String messageId,
            ChatGenerationResult.TokenUsage usage) {
        ChatGenerationResult res = new ChatGenerationResult();
        res.setAnswer(answer);
        res.setConversationId(conversationId);
        if (messageId != null) res.setMessageId(messageId);
        if (usage != null) {
            var meta = new ChatGenerationResult.Metadata();
            meta.recordTokenUsage(usage);
            res.setMetadata(meta);
        }
        return res;
    }

    static String resolveQuotaMessageId(ChatRequest request, String fallbackId) {
        return (request.getRequestId() == null || request.getRequestId().isBlank()) ? fallbackId : request.getRequestId().trim();
    }

    static int extractTokenValue(String usage, String key, Logger log) {
        try {
            Matcher m = Pattern.compile(key + "=(\\d+)").matcher(usage);
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Exception e) { log.warn("解析 token 值失败 - key: {}, usage: {}", key, usage, e); }
        return 0;
    }
}
