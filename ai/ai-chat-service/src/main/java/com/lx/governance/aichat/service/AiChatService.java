package com.lx.governance.aichat.service;

import com.lx.governance.agentplatform.runtime.PlatformRouteTarget;
import com.lx.governance.aichat.client.DeepSeekClient;
import com.lx.governance.aichat.client.UserProfileClientFixed;
import com.lx.governance.aichat.degradation.DegradationLevel;
import com.lx.governance.aichat.degradation.DegradationManager;
import com.lx.governance.aichat.degradation.DegradationStrategyExecutor;
import com.lx.governance.aichat.dto.ChatGenerationResult;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.dto.DoctorAssistantTaskResponse;
import com.lx.governance.aichat.dto.DoctorAssistantTaskStatus;
import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.evaluation.ChatEvaluationCollector;
import com.lx.governance.aichat.exception.AiServiceException;
import com.lx.governance.aichat.exception.ConversationException;
import com.lx.governance.aichat.exception.ErrorCode;
import com.lx.governance.aichat.metrics.AiChatMetrics;
import com.lx.governance.aichat.quota.QuotaService;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
@Slf4j
@RequiredArgsConstructor
public class AiChatService {
    @Autowired(required = false) private ChatEvaluationCollector evaluationCollector;
    private final UserProfileClientFixed userProfileClient;
    private final DeepSeekClient deepSeekClient;
    private final ChatHistorySearchService searchService;
    private final SessionContextService sessionContextService;
    private final AiChatMetrics metrics;
    private final ChatAsyncProcessingService chatAsyncProcessingService;
    private final ConversationExecutionGuard conversationExecutionGuard;
    private final ChatRequestIdempotencyService chatRequestIdempotencyService;
    private final QuotaService quotaService;
    private final DegradationManager degradationManager;
    private final DegradationStrategyExecutor degradationStrategyExecutor;
    private final LayeredMemoryOrchestrator layeredMemoryOrchestrator;
    private final ChatTurnPolicy policy;
    private final DoctorAssistantTaskRequestFactory doctorAssistantTaskRequestFactory;
    private final DoctorAssistantAgentGateway doctorAssistantAgentGateway;
    private final AgentConversationRouteRuntime agentConversationRouteRuntime;
    private final VisitorIdentityService visitorIdentityService;
    private final HighRiskFollowUpChat highRiskFollowUp;
    @Resource(name = "chatExecutor") private Executor chatExecutor;
    @Value("${ai-chat.chat-history.auto-recommend-enabled:true}") private boolean autoRecommendEnabled;
    @Value("${ai-chat.chat-history.recommend-count:3}") private int recommendCount;

    private void capture(Runnable a) { ChatTurnPolicy.captureSafely(evaluationCollector, a, log, "评测采集失败，继续返回业务结果"); }

    public CompletableFuture<ChatResponse> handleChatRequest(ChatRequest request) {
        ChatTurnOrder.begin(request);
        capture(() -> evaluationCollector.begin(request));
        try {
            return handleChatRequestInternal(request)
                    .whenComplete((res, err) -> capture(() -> evaluationCollector.complete(request, res, err)));
        } catch (RuntimeException ex) {
            capture(() -> evaluationCollector.complete(request, null, ex));
            throw ex;
        }
    }

    private CompletableFuture<ChatResponse> handleChatRequestInternal(ChatRequest request) {
        metrics.recordChatRequest();
        if (highRiskFollowUp.handles(request.getMessage())) {
            String sid = highRiskFollowUp.conversationId(request);
            try {
                return metrics.recordChatResponseAsync(() -> CompletableFuture.supplyAsync(
                        () -> followUpResponse(highRiskFollowUp.reply(request), sid), chatExecutor));
            } catch (RejectedExecutionException ex) {
                return CompletableFuture.completedFuture(followUpResponse(highRiskFollowUp.unavailable(request), sid));
            }
        }
        String sid = ChatTurnPolicy.ensureConversationId(request);
        String cid = visitorIdentityService.ensureCustomerId(request);
        if (visitorIdentityService.isVisitor(cid)) log.info("请求未提供 customerId，已切换为 visitor 模式 - conversationId: {}, visitorId: {}", sid, cid);
        ChatResponse early = policy.earlyResponse(request);
        if (early != null) return CompletableFuture.completedFuture(early);
        return metrics.recordChatResponseAsync(() -> {
            String corrId = UUID.randomUUID().toString();
            long start = System.currentTimeMillis();
            String msg = request.getMessage();
            log.info("开始处理聊天请求 - customerId: {}, groupId: {}, conversationId: {}, message: {}, correlationId: {}",
                    cid, request.getGroupId(), sid, msg == null || msg.length() <= 50 ? msg : msg.substring(0, 50) + "...", corrId);
            return chatRequestIdempotencyService.executeOrReplay(sid, request,
                            () -> conversationExecutionGuard.tryExecute(sid, () -> processConversationRequest(request, sid, corrId, start)))
                    .exceptionally(ex -> buildErrorResponse(request, corrId, start, ex));
        });
    }

    private CompletableFuture<ChatResponse> processConversationRequest(ChatRequest req, String sid, String corrId, long start) {
        try {
            quotaService.checkQuota(req.getCustomerId(), 4000);
            long ctxStart = System.currentTimeMillis();
            SessionContext ctx = metrics.recordContextAnalysis(() -> sessionContextService.getOrCreateContext(
                    sid, req.getCustomerId(), req.getGroupId(), req.getMessage(), req.getRequestId(), req.getMessageTimestamp()));
            metrics.recordStageLatency("session_context", System.currentTimeMillis() - ctxStart);
            log.info("会话上下文已准备 - sessionId: {}, intent: {}, phase: {}, correlationId: {}", sid, ctx.getUserIntent(), ctx.getConversationPhase(), corrId);

            long triggerStart = System.currentTimeMillis();
            TaskTriggerDecision trigger = policy.trigger(req, ctx);
            metrics.recordStageLatency("task_trigger_router", System.currentTimeMillis() - triggerStart);
            log.info("TaskTriggerRouter 判定完成 - conversationId: {}, route: {}, taskType: {}, reasons: {}, summary: {}, correlationId: {}",
                    sid, trigger.getRoute(), trigger.getTaskType(), trigger.getReasons(), trigger.getSummary(), corrId);
            capture(() -> evaluationCollector.context(req, ctx, trigger));
            metrics.recordTaskTriggerDecision(trigger);
            sessionContextService.recordTaskTriggerDecision(sid, trigger, req.getRequestId(), req.getMessageTimestamp());
            if (trigger.shouldUpgradeToAgent()) {
                metrics.recordAgentUpgradeTriggered();
                log.info("患者对话命中 Agent 升级条件 - conversationId: {}, taskType: {}, correlationId: {}", sid, trigger.getTaskType(), corrId);
            }
            return processChatAsync(req, ctx, sid, corrId, start, trigger);
        } catch (Exception e) {
            return CompletableFuture.completedFuture(buildErrorResponse(req, corrId, start, e));
        }
    }

    private CompletableFuture<ChatResponse> processChatAsync(ChatRequest req, SessionContext ctx, String sid,
            String corrId, long start, TaskTriggerDecision trigger) {
        boolean visitor = req != null && visitorIdentityService.isVisitor(req.getCustomerId());
        boolean skipProfile = !policy.loadProfile(visitor, ctx);
        return CompletableFuture.completedFuture((Void) null).thenComposeAsync(ignored -> {
            UserProfileDTO profile = skipProfile ? new UserProfileDTO() : fetchUserProfile(req.getCustomerId());
            if (!skipProfile) {
                long diagStart = System.currentTimeMillis();
                String question = policy.profileQuestion(req, ctx, profile, trigger);
                metrics.recordStageLatency("profile_diagnosis", System.currentTimeMillis() - diagStart);
                if (question != null) {
                    sessionContextService.updateContext(sid, req.getMessage(), question, req.getRequestId(), req.getMessageTimestamp());
                    try { chatAsyncProcessingService.handleChatCompleted(req, ChatTurnPolicy.generationResult(question, sid, null, null), "follow-up"); }
                    catch (Exception e) { log.error("保存追问对话历史失败 - conversationId: {}", sid, e); }
                    return CompletableFuture.completedFuture(ChatResponse.success(question, sid));
                }
            }
            var plan = policy.decide(req, ctx, trigger, visitor);
            long memStart = System.currentTimeMillis();
            LayeredMemories memories = plan.needsMemories() ? loadLayeredMemories(req, ctx, profile) : LayeredMemories.builder().build();
            metrics.recordStageLatency("memory_retrieval", System.currentTimeMillis() - memStart);
            log.info("上下文获取完成 - customerId: {}, 短期记忆数: {}, 长期记忆数: {}, correlationId: {}",
                    req.getCustomerId(), memories.getShortTermMemories().size(), memories.getLongTermMemories().size(), corrId);
            return CompletableFuture.completedFuture(switch (plan.route()) {
                case KNOWLEDGE -> buildKnowledgeQaResponse(req, sid, corrId, start, plan.answer());
                case PENDING -> pendingReview(req, sid, corrId, start);
                case ERROR -> ChatResponse.error(ChatTurnPolicy.FAILURE_REPLY);
                case FALLBACK -> fallbackToDirectChat(plan.reason(), req, ctx, sid, corrId, start, profile, memories);
                case AGENT -> invokeAgentOrFallback(req, ctx, sid, corrId, start, plan.trigger(), profile, memories);
                case DIRECT -> processDirectChat(req, ctx, sid, corrId, start, profile, memories, "DIRECT_CHAT", false);
            });
        }, chatExecutor);
    }

    private UserProfileDTO fetchUserProfile(String customerId) {
        long start = System.currentTimeMillis();
        try { return metrics.recordProfileFetch(() -> userProfileClient.requestUserProfile(customerId)); }
        catch (Exception ex) { log.warn("获取用户画像失败，本轮跳过画像补全 - customerId: {}", customerId, ex); return null; }
        finally { metrics.recordStageLatency("profile_fetch", System.currentTimeMillis() - start); }
    }

    private ChatResponse pendingReview(ChatRequest req, String sid, String corrId, long start) {
        log.info("检测到会话中已有待处理人工复核，短路跳过重复 Agent 调用 - conversationId: {}, correlationId: {}", sid, corrId);
        recordReply(req, sid, ChatTurnPolicy.PENDING_REPLY, "pending-review-short-circuit", null, corrId);
        metrics.recordAgentFallback("pending_review_short_circuit");
        metrics.recordRouteResult("PENDING_REVIEW_SHORT_CIRCUIT", false, System.currentTimeMillis() - start);
        return ChatResponse.success(ChatTurnPolicy.PENDING_REPLY, sid, null);
    }

    private ChatResponse invokeAgentOrFallback(ChatRequest req, SessionContext ctx, String sid, String corrId,
            long start, TaskTriggerDecision trigger, UserProfileDTO profile, LayeredMemories memories) {
        var agentReq = doctorAssistantTaskRequestFactory.buildPatientDialogRequest(req, ctx, profile, memories, trigger, corrId);
        long agentStart = System.currentTimeMillis();
        String taskType = trigger.getTaskType() != null ? trigger.getTaskType().name() : "UNKNOWN";
        try {
            DoctorAssistantTaskResponse res = doctorAssistantAgentGateway.analyzePatientTask(agentReq);
            capture(() -> evaluationCollector.agent(req, res));
            long duration = System.currentTimeMillis() - agentStart;
            metrics.recordStageLatency("agent_invoke", duration);
            var decision = agentConversationRouteRuntime.evaluateAgentResponse(res);
            if (decision.target() == PlatformRouteTarget.TERMINAL_ERROR) return ChatResponse.error(ChatTurnPolicy.FAILURE_REPLY);
            if (decision.target() == PlatformRouteTarget.DIRECT_CHAT_FALLBACK) {
                metrics.recordAgentInvocation(taskType, (res != null && DoctorAssistantTaskStatus.SKIPPED == res.getStatus()) ? "skipped" : "failure", duration);
                return fallbackToDirectChat(decision.reason(), req, ctx, sid, corrId, start, profile, memories);
            }
            metrics.recordAgentInvocation(taskType, res.getStatus() == DoctorAssistantTaskStatus.PENDING_APPROVAL ? "pending_approval" : "success", duration);
            log.info("Agent 返回可消费结果 - conversationId: {}, taskType: {}, status: {}, needsHumanReview: {}, pendingTaskPresent: {}, correlationId: {}",
                    sid, taskType, res.getStatus(), res.getNeedsHumanReview(), res.getPendingTask() != null, corrId);
            sessionContextService.recordAgentOutcome(sid, res, req.getRequestId(), req.getMessageTimestamp());
            metrics.recordConversationPathLatency("agent", System.currentTimeMillis() - start);
            metrics.recordRouteResult("AGENT_SUCCESS", false, System.currentTimeMillis() - start);
            if (res.getStructuredResult() != null && res.getStructuredResult().getUncertainties() != null
                    && res.getStructuredResult().getUncertainties().stream().anyMatch(i -> i != null && i.contains("触发患者侧安全拦截"))) {
                metrics.recordPatientSafetyInterception("PATIENT_TASK_SAFETY_RULE");
            }
            if (Boolean.TRUE.equals(res.getNeedsHumanReview())) metrics.recordHumanReviewRequest(taskType);
            recordReply(req, sid, res.getPatientSafeReply(), res.getTaskId(), null, corrId);
            return ChatResponse.success(res.getPatientSafeReply(), sid, res.getPatientVisibleEvidence());
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - agentStart;
            metrics.recordStageLatency("agent_invoke", duration);
            metrics.recordAgentInvocation(taskType, "failure", duration);
            log.error("Agent 调用失败，准备回退普通对话 - conversationId: {}, taskType: {}, correlationId: {}", sid, taskType, corrId, e);
            return fallbackToDirectChat("agent_exception", req, ctx, sid, corrId, start, profile, memories);
        }
    }

    private ChatResponse fallbackToDirectChat(String reason, ChatRequest req, SessionContext ctx, String sid,
            String corrId, long start, UserProfileDTO profile, LayeredMemories memories) {
        if (agentConversationRouteRuntime.fallbackDecision(reason).target() == PlatformRouteTarget.TERMINAL_ERROR) {
            return ChatResponse.error(ChatTurnPolicy.FAILURE_REPLY);
        }
        log.info("触发 Agent -> 普通对话回退 - conversationId: {}, reason: {}, correlationId: {}", sid, reason, corrId);
        metrics.recordAgentFallback(reason);
        metrics.recordConversationPathLatency("direct_chat_fallback", System.currentTimeMillis() - start);
        return processDirectChat(req, ctx, sid, corrId, start, profile, memories, "AGENT_FALLBACK", true);
    }

    private ChatResponse processDirectChat(ChatRequest req, SessionContext ctx, String sid, String corrId,
            long start, UserProfileDTO profile, LayeredMemories memories, String routeResult, boolean degraded) {
        long genStart = System.currentTimeMillis();
        ChatGenerationResult res = deepSeekClient.chat(req, profile, ctx, memories);
        metrics.recordStageLatency("model_generation", System.currentTimeMillis() - genStart);
        metrics.recordConversationPathLatency("direct_chat", System.currentTimeMillis() - start);
        metrics.recordRouteResult(routeResult, degraded, System.currentTimeMillis() - start);
        return buildChatResponse(req, sid, corrId, start, res);
    }

    private LayeredMemories loadLayeredMemories(ChatRequest req, SessionContext ctx, UserProfileDTO profile) {
        int count = policy.memoryCount(visitorIdentityService.isVisitor(req.getCustomerId()));
        LayeredMemories m = layeredMemoryOrchestrator.loadMemories(req.getGroupId(), req.getCustomerId(),
                req.getMessage(), ctx, profile, count > 0, count);
        metrics.recordMemoryRetrieval(m::getLongTermMemories);
        return m;
    }

    private ChatResponse buildChatResponse(ChatRequest req, String sid, String corrId, long start, ChatGenerationResult res) {
        sessionContextService.updateContext(sid, req.getMessage(), res.getAnswer(), req.getRequestId(), req.getMessageTimestamp());
        chatAsyncProcessingService.handleChatCompleted(req, res, corrId);
        if (res.getMetadata() != null && res.getMetadata().getUsage() != null) {
            int p = ChatTurnPolicy.extractTokenValue(res.getMetadata().getUsage(), "prompt_tokens", log);
            int c = ChatTurnPolicy.extractTokenValue(res.getMetadata().getUsage(), "completion_tokens", log);
            if (p > 0 && c > 0) settleQuota(req, res.getConversationId(), res.getMessageId(), p, c, corrId, false);
        }
        log.info("聊天请求处理完成 - customerId: {}, correlationId: {}, 耗时: {}ms", req.getCustomerId(), corrId, System.currentTimeMillis() - start);
        List<ChatResponse.SimilarConversation> recs = List.of();
        if (autoRecommendEnabled && degradationManager.isFeatureEnabled("recommendation")) {
            try {
                recs = searchService.findSimilarConversations(req.getCustomerId(), req.getMessage(), recommendCount).stream()
                        .map(d -> ChatResponse.SimilarConversation.builder().id(d.getId()).userMessage(d.getUserMessage())
                                .aiResponse(d.getAiResponse()).createTime(d.getCreateTime()).build()).toList();
            } catch (Exception e) { log.error("获取推荐失败 - customerId: {}, correlationId: {}", req.getCustomerId(), corrId, e); }
        }
        ChatResponse response = recs.isEmpty() ? ChatResponse.success(res.getAnswer(), res.getConversationId())
                : ChatResponse.successWithRecommendations(res.getAnswer(), res.getConversationId(), recs);
        addDegradationNotice(response);
        if (degradationManager.getCurrentLevel() == DegradationLevel.CRITICAL) {
            degradationStrategyExecutor.cacheResponse(req.getCustomerId(), req.getMessage(), response);
        }
        return response;
    }

    private ChatResponse buildKnowledgeQaResponse(ChatRequest req, String sid, String corrId, long start, MedicalKnowledgeQaService.QaResult qa) {
        ChatGenerationResult res = recordReply(req, sid, qa.answer(), "kb-qa-" + UUID.randomUUID(), qa.tokenUsage(), corrId);
        var u = qa.tokenUsage();
        if (u != null && u.promptTokens() != null && u.completionTokens() != null) {
            settleQuota(req, sid, res.getMessageId(), u.promptTokens(), u.completionTokens(), corrId, true);
        }
        metrics.recordConversationPathLatency("kb_qa", System.currentTimeMillis() - start);
        metrics.recordRouteResult("KB_QA", qa.uncertain(), System.currentTimeMillis() - start);
        ChatResponse response = ChatResponse.success(qa.answer(), sid, qa.patientVisibleEvidence());
        addDegradationNotice(response);
        return response;
    }

    private ChatGenerationResult recordReply(ChatRequest req, String sid, String reply, String msgId,
            ChatGenerationResult.TokenUsage usage, String corrId) {
        sessionContextService.updateContext(sid, req.getMessage(), reply, req.getRequestId(), req.getMessageTimestamp());
        ChatGenerationResult res = ChatTurnPolicy.generationResult(reply, sid, msgId, usage);
        chatAsyncProcessingService.handleChatCompleted(req, res, corrId);
        return res;
    }

    private void settleQuota(ChatRequest req, String convId, String msgId, int p, int c, String corrId, boolean kb) {
        try { quotaService.consumeQuota(req.getCustomerId(), convId, ChatTurnPolicy.resolveQuotaMessageId(req, msgId), p, c); }
        catch (Exception e) {
            if (kb) log.warn("知识问答用量结算失败，correlationId={}, 类型={}", corrId, e.getClass().getSimpleName());
            else log.error("更新配额失败 - customerId: {}, correlationId: {}", req.getCustomerId(), corrId, e);
        }
    }

    private static ChatResponse followUpResponse(HighRiskFollowUpChat.Result r, String convId) {
        ChatResponse res = ChatResponse.success(r.message(), convId);
        res.setFollowUp(r.followUp());
        return res;
    }

    private void addDegradationNotice(ChatResponse res) {
        String notice = degradationStrategyExecutor.getDegradationNotice();
        if (notice != null && res.getMessage() != null) res.setMessage(res.getMessage() + notice);
    }

    private ChatResponse buildErrorResponse(ChatRequest req, String corrId, long start, Throwable throwable) {
        Throwable actual = (throwable instanceof CompletionException && throwable.getCause() != null) ? throwable.getCause() : throwable;
        long duration = System.currentTimeMillis() - start;
        log.error("聊天请求处理失败 - customerId: {}, correlationId: {}, 耗时: {}ms", req.getCustomerId(), corrId, duration, actual);
        if (actual instanceof ConversationException ex) {
            return ChatResponse.error(ex.getErrorCode() == ErrorCode.CONVERSATION_BUSY ? ex.getErrorCode().getMessage() + ": 当前会话正在处理中，请稍后再试"
                    : ex.getErrorCode() == ErrorCode.MESSAGE_TOO_LONG ? "消息内容超过本轮预算，请分段发送" : ex.getErrorCode().getMessage());
        }
        if (actual instanceof RejectedExecutionException) {
            metrics.recordRouteResult("OVERLOAD_REJECTED", true, duration);
            return ChatResponse.error("当前服务负载较高，请稍后再试");
        }
        if (actual instanceof AiServiceException ex) {
            return ChatResponse.error(ex.getErrorCode() == ErrorCode.MESSAGE_TOO_LONG ? "消息内容超过本轮预算，请分段发送" : ex.getErrorCode().getMessage());
        }
        return ChatResponse.error("本轮对话未能完成，请稍后再试。");
    }
}
