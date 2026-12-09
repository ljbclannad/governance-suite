package com.lx.governance.aichat.service;

import com.lx.governance.agentplatform.runtime.PlatformRouteTarget;
import com.lx.governance.aichat.client.DeepSeekClient;
import com.lx.governance.aichat.client.UserProfileClientFixed;
import com.lx.governance.aichat.dto.ChatGenerationResult;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.PatientVisibleEvidence;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.StreamEvent;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.evaluation.ChatEvaluationCollector;
import com.lx.governance.aichat.metrics.AiChatMetrics;
import com.lx.governance.aichat.quota.QuotaService;
import com.lx.governance.aichat.stream.StreamResponseAccumulator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.scheduler.Schedulers;

@Service
@Slf4j
@RequiredArgsConstructor
public class AiChatStreamService {
    @Autowired(required = false) private ChatEvaluationCollector evaluationCollector;
    private final DeepSeekClient deepSeekClient;
    private final UserProfileClientFixed userProfileClient;
    private final SessionContextService sessionContextService;
    private final ChatAsyncProcessingService chatAsyncProcessingService;
    private final AiChatMetrics metrics;
    private final QuotaService quotaService;
    private final LayeredMemoryOrchestrator layeredMemoryOrchestrator;
    private final ChatTurnPolicy policy;
    private final DoctorAssistantTaskRequestFactory doctorAssistantTaskRequestFactory;
    private final DoctorAssistantAgentGateway doctorAssistantAgentGateway;
    private final AgentConversationRouteRuntime agentConversationRouteRuntime;
    private final VisitorIdentityService visitorIdentityService;
    private final HighRiskFollowUpChat highRiskFollowUp;
    private final ChatRequestIdempotencyService idempotencyService;

    private void capture(Runnable a) { ChatTurnPolicy.captureSafely(evaluationCollector, a, log, "流式评测采集失败，继续返回业务事件"); }

    public Flux<StreamEvent> handleChatStreamRequest(ChatRequest request) {
        // 统一初始化本轮消息序号，保证同一会话多轮持久化排序一致
        ChatTurnOrder.begin(request);
        return Flux.defer(() -> {
            ChatTurnPolicy.ensureConversationId(request);
            // 高风险随访只做并发去重（不回放旧状态），普通对话走带缓存回放的流式幂等控制
            return highRiskFollowUp.handles(request.getMessage())
                    ? idempotencyService.executeStreamInFlight(request, () -> executeChatStreamRequest(request))
                    : idempotencyService.executeStreamOrReplay(request, () -> executeChatStreamRequest(request));
        });
    }

    private Flux<StreamEvent> executeChatStreamRequest(ChatRequest request) {
        return Flux.defer(() -> {
            // 浅拷贝请求隔离后续上下文与幂等字段变更（排除内部评测上下文避免循环引用）
            ChatRequest copy = new ChatRequest();
            BeanUtils.copyProperties(request, copy, "evaluationCaptureContext");
            capture(() -> evaluationCollector.begin(copy));
            try { return handleChatStreamRequestInternal(copy); }
            catch (RuntimeException ex) {
                StreamResponseAccumulator failed = new StreamResponseAccumulator();
                failed.markFailed("stream_initialization_error");
                capture(() -> evaluationCollector.completeStream(copy, failed, "ON_ERROR"));
                return Flux.error(ex);
            }
        });
    }

    private Flux<StreamEvent> handleChatStreamRequestInternal(ChatRequest request) {
        metrics.recordChatRequest();
        // 快速路径 1：命中高风险随访信号或医生进度追问，绕过常规路由与 LLM 直接返回状态
        if (highRiskFollowUp.handles(request.getMessage())) {
            String sid = highRiskFollowUp.conversationId(request);
            return trackSimpleStream(Flux.concat(Flux.just(StreamEvent.start(sid)),
                    Mono.fromCallable(() -> followUpContent(highRiskFollowUp.reply(request))).subscribeOn(Schedulers.boundedElastic())
                            .onErrorResume(RejectedExecutionException.class, ex -> Mono.just(followUpContent(highRiskFollowUp.unavailable(request)))),
                    Flux.just(StreamEvent.done(sid, null))), request);
        }
        String sid = ChatTurnPolicy.ensureConversationId(request);
        String cid = visitorIdentityService.ensureCustomerId(request);
        if (request.getCustomerId() == null || request.getCustomerId().isBlank()) request.setCustomerId(cid);
        // 快速路径 2：熔断开启或同会话缓存命中时直接短路返回，不再触发下游模型调用
        ChatResponse early = policy.earlyResponse(request);
        if (early != null) return trackSimpleStream(patientReply(sid, early.getMessage(), early.getPatientVisibleEvidence()), request);

        String corrId = UUID.randomUUID().toString();
        long start = System.currentTimeMillis();
        log.info("开始处理流式聊天请求 - customerId: {}, conversationId: {}, correlationId: {}", cid, sid, corrId);
        StreamResponseAccumulator acc = new StreamResponseAccumulator();
        return processStreamRequest(request, sid, corrId)
                // 仅在首次收到带用量统计的 DONE 帧时扣除额度，防止重订阅或异常流重复扣减
                .concatMap(ev -> (ev.getType() != StreamEvent.EventType.DONE || ev.getTokenUsage() == null || acc.isCompleted())
                        ? Mono.just(ev) : Mono.fromRunnable(() -> consumeQuota(request, sid, ev.getTokenUsage(), corrId))
                                .thenReturn(ev).subscribeOn(Schedulers.boundedElastic()))
                .doOnNext(ev -> {
                    acc.accumulate(ev);
                    capture(() -> evaluationCollector.event(request, ev));
                    // 正常流结束时增量更新 Redis 会话上下文，供下一轮意图与指代消解使用
                    if (ev.getType() == StreamEvent.EventType.DONE) {
                        try {
                            sessionContextService.updateContext(sid, request.getMessage(), acc.getFullContent(),
                                    request.getRequestId(), request.getMessageTimestamp());
                        } catch (Exception e) { log.error("更新会话上下文失败 - sessionId: {}", sid, e); }
                    }
                })
                .doFinally(sig -> {
                    // 按流终止信号判定终态（客户端取消 / 管道异常 / 未收到 DONE 的不完整流）
                    if (sig == SignalType.CANCEL) acc.markInterrupted("client_cancelled");
                    else if (sig == SignalType.ON_ERROR) acc.markFailed("stream_pipeline_error");
                    if (sig == SignalType.ON_COMPLETE && !acc.isCompleted() && !acc.hasError()) acc.markFailed("stream_incomplete");
                    capture(() -> evaluationCollector.completeStream(request, acc, sig.name()));
                    log.info("流式聊天请求处理完成 - customerId: {}, correlationId: {}, state: {}, reason: {}, 耗时: {}ms",
                            request.getCustomerId(), corrId, acc.getCompletionState(), acc.getTerminalReason(), System.currentTimeMillis() - start);
                    // 仅完整成功且无错误的流式回复才异步落库并触发长期记忆抽取
                    if (acc.isCompleted() && !acc.hasError()) saveHistory(request, acc, corrId);
                })
                .onErrorResume(ex -> {
                    log.error("流式聊天请求处理失败 - customerId: {}, correlationId: {}", request.getCustomerId(), corrId, ex);
                    return Flux.just(StreamEvent.error(ChatTurnPolicy.FAILURE_REPLY, 1000));
                });
    }

    private Flux<StreamEvent> trackSimpleStream(Flux<StreamEvent> stream, ChatRequest request) {
        StreamResponseAccumulator acc = new StreamResponseAccumulator();
        return stream.doOnNext(ev -> { acc.accumulate(ev); capture(() -> evaluationCollector.event(request, ev)); })
                .doFinally(sig -> capture(() -> evaluationCollector.completeStream(request, acc, sig.name())));
    }

    private static StreamEvent followUpContent(HighRiskFollowUpChat.Result r) {
        StreamEvent ev = StreamEvent.content(r.message());
        ev.setFollowUp(r.followUp());
        return ev;
    }

    private void saveHistory(ChatRequest request, StreamResponseAccumulator acc, String corrId) {
        try {
            String full = acc.getFullContent();
            if (full == null || full.isEmpty()) { log.warn("流式响应内容为空，跳过保存 - correlationId: {}", corrId); return; }
            var u = acc.getTokenUsage();
            var usage = u == null ? null : ChatGenerationResult.TokenUsage.fromCounts(u.getPromptTokens(), u.getCompletionTokens(), u.getTotalTokens());
            chatAsyncProcessingService.handleChatCompleted(request,
                    ChatTurnPolicy.generationResult(full, acc.getConversationId(), "msg-" + UUID.randomUUID(), usage), corrId);
        } catch (Exception e) { log.error("保存流式响应到历史失败 - correlationId: {}", corrId, e); }
    }

    private void consumeQuota(ChatRequest req, String convId, StreamEvent.TokenUsage u, String corrId) {
        try { quotaService.consumeQuota(req.getCustomerId(), convId, ChatTurnPolicy.resolveQuotaMessageId(req, "msg-" + UUID.randomUUID()), u.getPromptTokens(), u.getCompletionTokens()); }
        catch (Exception e) { log.error("更新流式响应配额失败 - correlationId: {}", corrId, e); }
    }

    private Flux<StreamEvent> processStreamRequest(ChatRequest request, String sid, String corrId) {
        return Mono.fromCallable(() -> {
            // 阶段 1：前置配额预检，并构建/拉取本轮会话上下文（含意图分析与对话阶段识别）
            quotaService.checkQuota(request.getCustomerId(), 4000);
            SessionContext ctx = sessionContextService.getOrCreateContext(sid, request.getCustomerId(),
                    request.getGroupId(), request.getMessage(), request.getRequestId(), request.getMessageTimestamp());
            log.info("会话上下文已准备 - sessionId: {}, intent: {}, phase: {}, correlationId: {}", sid, ctx.getUserIntent(), ctx.getConversationPhase(), corrId);
            return ctx;
        }).flatMapMany(ctx -> {
            // 阶段 2：任务触发路由判定（直聊 / 知识问答 / 升级医生助手）并记录审计指标
            TaskTriggerDecision trigger = policy.trigger(request, ctx);
            sessionContextService.recordTaskTriggerDecision(sid, trigger, request.getRequestId(), request.getMessageTimestamp());
            capture(() -> evaluationCollector.context(request, ctx, trigger));
            metrics.recordTaskTriggerDecision(trigger);
            // 阶段 3：按访客身份与意图决定是否拉取画像；若满足画像补全追问条件则直接输出追问结束本轮
            boolean visitor = visitorIdentityService.isVisitor(request.getCustomerId()), loadProf = policy.loadProfile(visitor, ctx);
            UserProfileDTO profile = loadProf ? fetchProfile(request.getCustomerId()) : new UserProfileDTO();
            String question = loadProf ? policy.profileQuestion(request, ctx, profile, trigger) : null;
            if (question != null) return patientReply(sid, question, null);
            // 阶段 4：综合知识库问答与 Agent 放行门禁得出最终执行计划，仅在直聊/降级/Agent 路径按需检索记忆
            var plan = policy.decide(request, ctx, trigger, visitor);
            var memories = plan.needsMemories() ? loadMemories(request, ctx, profile, corrId) : LayeredMemories.builder().build();
            // 阶段 5：分发至对应输出流（知识库非流式包装、待复核短路提示、错误帧、LLM 直聊流、医生助手 Agent 流）
            return switch (plan.route()) {
                case KNOWLEDGE -> patientReply(sid, plan.answer().answer(), plan.answer().patientVisibleEvidence()).map(ev -> {
                    var u = plan.answer().tokenUsage();
                    if (ev.getType() == StreamEvent.EventType.DONE && u != null) {
                        ev.setTokenUsage(new StreamEvent.TokenUsage(u.promptTokens(), u.completionTokens(), u.totalTokens()));
                    }
                    return ev;
                });
                case PENDING -> patientReply(sid, ChatTurnPolicy.PENDING_REPLY, null);
                case ERROR -> Flux.just(StreamEvent.error(ChatTurnPolicy.FAILURE_REPLY, 3002));
                case DIRECT, FALLBACK -> deepSeekClient.chatStream(request, profile, ctx, memories);
                case AGENT -> invokeAgentStream(request, ctx, sid, corrId, plan.trigger(), profile, memories);
            };
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private Flux<StreamEvent> patientReply(String sid, String reply, List<PatientVisibleEvidence> evidence) {
        var start = Flux.just(StreamEvent.start(sid));
        if (evidence != null && !evidence.isEmpty()) {
            start = start.concatWithValues(StreamEvent.status("evidence", "已附带患者可见证据卡片", Map.of("count", evidence.size(), "items", evidence)));
        }
        return start.concatWithValues(StreamEvent.content(reply), StreamEvent.done(sid, null));
    }

    private Flux<StreamEvent> invokeAgentStream(ChatRequest req, SessionContext ctx, String sid,
            String corrId, TaskTriggerDecision trigger, UserProfileDTO profile, LayeredMemories memories) {
        var agentReq = doctorAssistantTaskRequestFactory.buildPatientDialogRequest(req, ctx, profile, memories, trigger, corrId);
        // 先向下游推 START 与 agent 状态帧，再订阅医生助手 SSE 流并校验终态结果
        return Flux.concat(Flux.just(StreamEvent.start(sid)), Flux.just(StreamEvent.status("agent", "正在请医生助手分析你的问题", null)),
                Flux.defer(() -> doctorAssistantAgentGateway.analyzePatientTaskStream(agentReq)).doOnNext(ev -> {
                    var result = ev.getEvaluationTaskResponse();
                    if (result != null) {
                        // 若医生助手返回非可用状态（跳过/失败等），抛出异常触发下文统一降级判定
                        if (agentConversationRouteRuntime.evaluateAgentResponse(result).target() != PlatformRouteTarget.AGENT) {
                            throw new IllegalStateException("医生助手未返回可用结果");
                        }
                        sessionContextService.recordAgentOutcome(sid, result, req.getRequestId(), req.getMessageTimestamp());
                    }
                }).onErrorResume(ex -> agentConversationRouteRuntime.fallbackDecision("agent_exception").target() == PlatformRouteTarget.TERMINAL_ERROR
                        ? Flux.just(StreamEvent.error(ChatTurnPolicy.FAILURE_REPLY, 3002))
                        // 降级直聊前过滤掉重复的 START 帧，保持整条患者 SSE 只有一个 START 开头
                        : deepSeekClient.chatStream(req, profile, ctx, memories).filter(e -> e.getType() != StreamEvent.EventType.START)));
    }

    private UserProfileDTO fetchProfile(String cid) {
        if (visitorIdentityService.isVisitor(cid)) return new UserProfileDTO();
        try { return userProfileClient.requestUserProfile(cid); }
        catch (Exception e) { log.warn("获取用户画像失败，本轮跳过画像补全 - customerId: {}", cid, e); return null; }
    }

    private LayeredMemories loadMemories(ChatRequest req, SessionContext ctx, UserProfileDTO profile, String corrId) {
        try {
            int count = policy.memoryCount(visitorIdentityService.isVisitor(req.getCustomerId()));
            return layeredMemoryOrchestrator.loadMemories(req.getGroupId(), req.getCustomerId(), req.getMessage(), ctx, profile, count > 0, count);
        } catch (Exception e) { log.error("记忆检索失败 - correlationId: {}", corrId, e); return LayeredMemories.builder().build(); }
    }
}
