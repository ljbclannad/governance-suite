package com.lx.governance.aichat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.DoctorAssistantTaskResponse;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import io.github.resilience4j.retry.annotation.Retry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@Slf4j
public class SessionContextService {
    private static final String DEFAULT_TOPIC = "健康咨询", DEFAULT_PHASE = "consulting",
            DEFAULT_INTENT = "general_health_consultation", DEFAULT_COMPLEXITY = "simple",
            CONTEXT_KEY_PREFIX = "ai:session:owned-context:";
    private static final long CONTEXT_TTL_MINUTES = 30;
    private static final List<String> FOLLOW_UP_PREFIXES = List.of("那", "还是", "仍然", "依旧", "接下来", "之前", "这次");
    private static final Map<String, List<String>> TOPIC_KEYWORDS = Map.of(
            "血糖管理", List.of("血糖", "糖尿病", "胰岛素", "血糖仪", "降糖"),
            "饮食咨询", List.of("饮食", "吃", "食物", "营养", "菜谱", "食谱", "餐"),
            "减肥", List.of("减肥", "体重", "瘦身", "减重", "肥胖", "瘦"),
            "血压管理", List.of("血压", "高血压", "低血压", "血压计"),
            "运动健康", List.of("运动", "锻炼", "健身", "跑步", "散步", "走路"),
            "用药咨询", List.of("药", "吃药", "服药", "用药", "药物", "处方"),
            "睡眠健康", List.of("睡眠", "失眠", "睡觉", "休息", "困"));
    private static final Object[] CONTEXT_LOCKS = IntStream.range(0, 256).mapToObj(i -> new Object()).toArray();

    @Autowired private RedisTemplate<String, String> redisTemplate;
    @Autowired private DeepSeekIntentAnalyzer intentAnalyzer;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private static Object lockFor(String id) { return CONTEXT_LOCKS[Math.floorMod(id.hashCode(), CONTEXT_LOCKS.length)]; }

    @Retry(name = "sessionContext", fallbackMethod = "getContextFallback")
    public SessionContext getOrCreateContext(String conversationId, String customerId, String groupId, String currentMessage) {
        return getOrCreateContext(conversationId, customerId, groupId, currentMessage, null, null);
    }

    @Retry(name = "sessionContext", fallbackMethod = "getContextFallbackWithRequest")
    public SessionContext getOrCreateContext(String convId, String customerId, String groupId,
            String msg, String requestId, Long messageTimestamp) {
        synchronized (lockFor(convId)) {
            String key = CONTEXT_KEY_PREFIX + convId;
            long eventTs = resolveEventTimestamp(messageTimestamp);
            try {
                SessionContext ctx = getFromRedis(key);
                if (ctx == null) {
                    SessionContext legacy = getFromRedis("ai:session:context:" + convId);
                    if (legacy != null && customerId != null && customerId.equals(legacy.getCustomerId())) {
                        ctx = legacy;
                        saveToRedis(key, ctx);
                    }
                }
                if (ctx != null && (customerId == null || !customerId.equals(ctx.getCustomerId()))) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "会话归属不匹配");
                }
                if (ctx == null) {
                    ctx = intentAnalyzer.analyzeIntentWithTimeout(msg, Collections.emptyList(), 5000);
                    if (ctx == null) ctx = createDefaultContext(convId, customerId, groupId);
                    ctx.setConversationId(convId); ctx.setCustomerId(customerId); ctx.setGroupId(groupId);
                    long now = System.currentTimeMillis();
                    ctx.setSessionStartTime(now); ctx.setLastUpdateTime(now); ctx.setMessageCount(1);
                    ctx.setContextVersion(1L); ctx.setLastMessageAt(eventTs); ctx.setLastProcessedRequestId(requestId);
                    saveToRedis(key, ctx);
                    return ctx;
                }
                if (isStaleWrite(ctx, eventTs)) {
                    log.info("检测到乱序上下文请求，复用当前最新上下文 - conversationId: {}, requestId: {}, eventTimestamp: {}, lastMessageAt: {}",
                            convId, requestId, eventTs, ctx.getLastMessageAt());
                    return ctx;
                }
                if (shouldReanalyzeIntent(ctx, msg)) {
                    var recent = ctx.getRecentSummaries();
                    SessionContext updated = intentAnalyzer.analyzeIntentWithTimeout(msg, recent == null ? Collections.emptyList() : recent, 5000);
                    if (updated != null) {
                        ctx.setCurrentTopic(updated.getCurrentTopic()); ctx.setConversationPhase(updated.getConversationPhase());
                        ctx.setMentionedEntities(updated.getMentionedEntities()); ctx.setExtractedData(updated.getExtractedData());
                        ctx.setUserIntent(updated.getUserIntent()); ctx.setPendingQuestions(updated.getPendingQuestions());
                        ctx.setComplexity(updated.getComplexity());
                        updateWriteMetadata(ctx, requestId, eventTs);
                        saveToRedis(key, ctx);
                        return ctx;
                    }
                }
                if (ctx.getLastMessageAt() == null || eventTs > ctx.getLastMessageAt()) {
                    ctx.setLastMessageAt(eventTs); ctx.setLastProcessedRequestId(requestId);
                    ctx.setContextVersion(nextVersion(ctx.getContextVersion()));
                    saveToRedis(key, ctx);
                }
                return ctx;
            } catch (ResponseStatusException ex) { throw ex; }
            catch (Exception e) { log.error("获取会话上下文失败: conversationId={}", convId, e); return createDefaultContext(convId, customerId, groupId); }
        }
    }

    public void recordFollowUpTurn(ChatRequest req, long receivedAt, Long taskId, String taskStatus) {
        String convId = req.getConversationId();
        synchronized (lockFor(convId)) {
            String key = CONTEXT_KEY_PREFIX + convId;
            SessionContext ctx = getFromRedis(key);
            if (ctx == null) ctx = getFromRedis("ai:session:context:" + convId);
            if (ctx != null && !Objects.equals(req.getCustomerId(), ctx.getCustomerId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "会话归属不匹配");
            }
            if (ctx == null) ctx = createDefaultContext(convId, req.getCustomerId(), req.getGroupId());
            if (isStaleWrite(ctx, receivedAt)) return;
            boolean sameReq = req.getRequestId() != null && !req.getRequestId().isBlank() && req.getRequestId().equals(ctx.getLastProcessedRequestId());
            boolean sameTurn = sameReq || (Objects.equals(ctx.getLastMessageAt(), receivedAt)
                    && Objects.equals(ctx.getLastProcessedRequestId(), req.getRequestId()));
            if (!sameTurn) appendSummary(ctx, req.getMessage(), receivedAt);
            if (taskId != null) {
                if (ctx.getExtractedData() == null) ctx.setExtractedData(new HashMap<>());
                ctx.getExtractedData().put("followUpTaskId", taskId);
                ctx.getExtractedData().put("followUpTaskStatus", taskStatus);
            }
            updateWriteMetadata(ctx, null, receivedAt);
            ctx.setLastProcessedRequestId(req.getRequestId());
            saveToRedis(key, ctx);
        }
    }

    public void updateContext(String convId, String userMsg, String aiRes) { updateContext(convId, userMsg, aiRes, null, null); }
    public void updateContext(String convId, String userMsg, String aiRes, String reqId, Long ts) {
        mutateExisting(convId, reqId, ts, "上下文", true, ctx -> { appendSummary(ctx, userMsg, System.currentTimeMillis()); return true; });
    }

    public void recordTaskTriggerDecision(String convId, TaskTriggerDecision decision) { recordTaskTriggerDecision(convId, decision, null, null); }
    public void recordTaskTriggerDecision(String convId, TaskTriggerDecision d, String reqId, Long ts) {
        mutateExisting(convId, reqId, ts, "任务触发判定", true, ctx -> {
            if (d == null) { log.warn("任务触发判定为空，跳过记录: conversationId={}", convId); return false; }
            ctx.setLastTaskTriggerRoute(d.getRoute()); ctx.setLastTaskType(d.getTaskType());
            ctx.setLastTaskTriggerReasons(new ArrayList<>(d.getReasons())); ctx.setLastTaskTriggerSummary(d.getSummary());
            ctx.setLastTaskTriggerAt(System.currentTimeMillis());
            return true;
        });
    }

    public void recordAgentOutcome(String convId, DoctorAssistantTaskResponse res) { recordAgentOutcome(convId, res, null, null); }
    public void recordAgentOutcome(String convId, DoctorAssistantTaskResponse res, String reqId, Long ts) {
        if (res == null) return;
        mutateExisting(convId, reqId, ts, "agent执行结果", false, ctx -> {
            ctx.setLastAgentReviewStatus(res.getStatus() != null ? res.getStatus().name() : null);
            ctx.setLastAgentPendingTaskId(res.getPendingTask() != null ? res.getPendingTask().getPendingTaskId() : null);
            ctx.setLastAgentExecutionPath(res.getExecutionPath());
            ctx.setLastAgentOutcomeAt(System.currentTimeMillis());
            return true;
        });
    }

    private void mutateExisting(String convId, String reqId, Long ts, String label, boolean warnMissing, Predicate<SessionContext> mutator) {
        synchronized (lockFor(convId)) {
            String key = CONTEXT_KEY_PREFIX + convId;
            long eventTs = resolveEventTimestamp(ts);
            try {
                SessionContext ctx = getFromRedis(key);
                if (ctx == null) { if (warnMissing) log.warn("{}上下文不存在，跳过操作: conversationId={}", label, convId); return; }
                if ((ts == null && reqId != null && !reqId.equals(ctx.getLastProcessedRequestId())) || isStaleWrite(ctx, eventTs)) {
                    log.info("跳过乱序{}更新 - conversationId: {}, requestId: {}", label, convId, reqId);
                    return;
                }
                if (mutator.test(ctx)) { updateWriteMetadata(ctx, reqId, eventTs); saveToRedis(key, ctx); }
            } catch (Exception e) { log.error("更新{}失败: conversationId={}", label, convId, e); }
        }
    }

    private static void appendSummary(SessionContext ctx, String msg, long ts) {
        ctx.setMessageCount((ctx.getMessageCount() != null ? ctx.getMessageCount() : 1) + 1);
        List<MessageSummary> sums = ctx.getRecentSummaries();
        if (sums == null) { sums = new ArrayList<>(); ctx.setRecentSummaries(sums); }
        sums.add(MessageSummary.builder().userMessage(msg == null ? "" : (msg.length() <= 50 ? msg : msg.substring(0, 50) + "...")).timestamp(ts).build());
        int win = "complex".equals(ctx.getComplexity()) ? 5 : 3;
        sums.subList(0, Math.max(0, sums.size() - win)).clear();
    }

    private SessionContext getFromRedis(String key) {
        try {
            String json = redisTemplate.opsForValue().get(key);
            return json == null ? null : objectMapper.readValue(json, SessionContext.class);
        } catch (Exception e) { log.error("从Redis读取上下文失败: key={}", key, e); return null; }
    }

    private void saveToRedis(String key, SessionContext context) {
        try { redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(context), CONTEXT_TTL_MINUTES, TimeUnit.MINUTES); }
        catch (Exception e) { log.error("保存上下文到Redis失败: key={}", key, e); }
    }

    private SessionContext createDefaultContext(String convId, String customerId, String groupId) {
        return SessionContext.builder().conversationId(convId).customerId(customerId).groupId(groupId)
                .currentTopic(DEFAULT_TOPIC).conversationPhase(DEFAULT_PHASE).mentionedEntities(new ArrayList<>())
                .extractedData(new HashMap<>()).userIntent(SessionContext.UNKNOWN_INTENT).pendingQuestions(new ArrayList<>())
                .complexity(DEFAULT_COMPLEXITY).recentSummaries(new ArrayList<>()).sessionStartTime(System.currentTimeMillis())
                .messageCount(1).build();
    }

    private SessionContext getContextFallback(String convId, String custId, String grpId, String msg, Throwable t) {
        if (t instanceof ResponseStatusException ex) throw ex;
        log.warn("会话上下文服务降级: conversationId={}", convId);
        return createDefaultContext(convId, custId, grpId);
    }

    private SessionContext getContextFallbackWithRequest(String convId, String custId, String grpId, String msg, String reqId, Long ts, Throwable t) {
        if (t instanceof ResponseStatusException ex) throw ex;
        log.warn("会话上下文服务降级: conversationId={}, requestId={}", convId, reqId);
        return createDefaultContext(convId, custId, grpId);
    }

    private boolean shouldReanalyzeIntent(SessionContext ctx, String msg) {
        Integer count = ctx.getMessageCount();
        if (count == null || count <= 1 || !DEFAULT_INTENT.equals(ctx.getUserIntent())
                || (ctx.getPendingQuestions() != null && !ctx.getPendingQuestions().isEmpty()) || count % 5 == 0) return true;
        if (msg != null && ctx.getRecentSummaries() != null && !ctx.getRecentSummaries().isEmpty()
                && msg.strip().length() <= 20 && FOLLOW_UP_PREFIXES.stream().anyMatch(msg.strip()::startsWith)) return true;
        if (ctx.getCurrentTopic() != null && msg != null) {
            String lower = msg.toLowerCase();
            for (var e : TOPIC_KEYWORDS.entrySet()) {
                if (!e.getKey().equals(ctx.getCurrentTopic()) && e.getValue().stream().anyMatch(lower::contains)) return true;
            }
        }
        return System.currentTimeMillis() - (ctx.getLastUpdateTime() != null ? ctx.getLastUpdateTime() : 0L) > 600_000L;
    }

    private void updateWriteMetadata(SessionContext ctx, String reqId, long eventTs) {
        ctx.setLastUpdateTime(System.currentTimeMillis());
        ctx.setLastMessageAt(eventTs);
        if (reqId != null && !reqId.isBlank()) ctx.setLastProcessedRequestId(reqId);
        ctx.setContextVersion(nextVersion(ctx.getContextVersion()));
    }

    private static long resolveEventTimestamp(Long ts) { return ts != null && ts > 0 ? ts : System.currentTimeMillis(); }
    private static boolean isStaleWrite(SessionContext ctx, long ts) { return ctx != null && ctx.getLastMessageAt() != null && ts < ctx.getLastMessageAt(); }
    private static long nextVersion(Long v) { return v == null || v < 1 ? 1L : v + 1; }
}
