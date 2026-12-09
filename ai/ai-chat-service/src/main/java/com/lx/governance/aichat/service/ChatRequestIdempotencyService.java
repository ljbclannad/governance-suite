package com.lx.governance.aichat.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.dto.StreamEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

@Service
@Slf4j
@RequiredArgsConstructor
public class ChatRequestIdempotencyService {
    private static final String RESPONSE_KEY_PREFIX = "ai:chat:idempotency:v2:";
    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;
    private final Map<String, CompletableFuture<ChatResponse>> inFlightResponses = new ConcurrentHashMap<>();
    private final Map<String, Flux<StreamEvent>> streamResponses = new ConcurrentHashMap<>();
    @Value("${ai-chat.idempotency.response-ttl-minutes:10}") private long responseTtlMinutes = 10;

    public Flux<StreamEvent> executeStreamOrReplay(ChatRequest req, Supplier<Flux<StreamEvent>> supplier) { return executeStream(req, supplier, true); }
    public Flux<StreamEvent> executeStreamInFlight(ChatRequest req, Supplier<Flux<StreamEvent>> supplier) { return executeStream(req, supplier, false); }

    private Flux<StreamEvent> executeStream(ChatRequest req, Supplier<Flux<StreamEvent>> supplier, boolean replay) {
        return Flux.defer(() -> {
            String rid = normalizeRequestId(req);
            // 未携带 requestId 时不做跨请求去重，直接创建新流
            if (rid == null) return supplier.get();
            // 隔离普通对话流（stream:）与高风险随访流（follow-up:）的幂等键，并复用在途共享流
            String key = (replay ? "stream:" : "follow-up:") + key(req.getConversationId(), rid);
            return streamResponses.computeIfAbsent(key, ignored -> createSharedStream(key, supplier, replay));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private Flux<StreamEvent> createSharedStream(String key, Supplier<Flux<StreamEvent>> supplier, boolean replay) {
        AtomicReference<Flux<StreamEvent>> shared = new AtomicReference<>();
        Flux<StreamEvent> source = Flux.defer(() -> {
            List<StreamEvent> events = new ArrayList<>();
            // 开启 replay 时先查 Redis 已完成帧序列，未命中再执行实际流式生成并缓存成功结果
            return (replay ? readStreamCache(key) : Flux.<StreamEvent>empty()).switchIfEmpty(Flux.defer(supplier)).doOnNext(events::add)
                    .doOnComplete(() -> {
                        boolean ok = events.stream().anyMatch(e -> e.getType() == StreamEvent.EventType.DONE)
                                && events.stream().noneMatch(e -> e.getType() == StreamEvent.EventType.ERROR);
                        // 仅当收到 DONE 且全过程无 ERROR 时写入缓存并延迟清理；失败/未完成立即移除以允许同 requestId 重试
                        if (replay && ok) {
                            try { redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(events), Duration.ofMinutes(responseTtlMinutes)); }
                            catch (Exception ex) { log.warn("写入流式请求缓存失败，保留本地回放", ex); }
                            Schedulers.parallel().schedule(() -> streamResponses.remove(key, shared.get()), responseTtlMinutes, TimeUnit.MINUTES);
                        } else streamResponses.remove(key, shared.get());
                    })
                    .doOnError(ex -> streamResponses.remove(key, shared.get()));
        });
        // 通过 .cache() 让相同 requestId 的并发订阅者共享同一次上游执行与事件序列
        shared.set(source.cache());
        return shared.get();
    }

    private Flux<StreamEvent> readStreamCache(String key) {
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json != null && !json.isBlank()) return Flux.fromIterable(objectMapper.readValue(json, new TypeReference<List<StreamEvent>>() {}));
        } catch (Exception ex) { log.warn("读取流式请求缓存失败", ex); }
        return Flux.empty();
    }

    public CompletableFuture<ChatResponse> executeOrReplay(String convId, ChatRequest req, Supplier<CompletableFuture<ChatResponse>> supplier) {
        String rid = normalizeRequestId(req);
        if (rid == null) return supplier.get();
        Optional<ChatResponse> cached = getCompletedResponse(convId, rid);
        if (cached.isPresent()) {
            log.info("命中已完成请求幂等缓存 - conversationId: {}, requestId: {}", convId, rid);
            return CompletableFuture.completedFuture(cached.get());
        }
        String k = key(convId, rid);
        CompletableFuture<ChatResponse> res = new CompletableFuture<>();
        CompletableFuture<ChatResponse> existing = inFlightResponses.putIfAbsent(k, res);
        if (existing != null) return existing;
        try {
            Optional<ChatResponse> completed = getCompletedResponse(convId, rid);
            if (completed.isPresent()) { inFlightResponses.remove(k, res); res.complete(completed.get()); return res; }
            supplier.get().whenComplete((r, ex) -> {
                if (ex == null && r != null && Boolean.TRUE.equals(r.getSuccess())) cacheCompletedResponse(convId, rid, r);
                inFlightResponses.remove(k, res);
                if (ex == null) res.complete(r); else res.completeExceptionally(ex);
            });
        } catch (RuntimeException ex) { inFlightResponses.remove(k, res); res.completeExceptionally(ex); throw ex; }
        return res;
    }

    public Optional<ChatResponse> getCompletedResponse(ChatRequest req) {
        String rid = normalizeRequestId(req);
        return rid == null ? Optional.empty() : getCompletedResponse(req.getConversationId(), rid);
    }

    public Optional<ChatResponse> getCompletedResponse(String convId, String rid) {
        if (isBlank(convId) || isBlank(rid)) return Optional.empty();
        try {
            String json = redisTemplate.opsForValue().get(key(convId, rid));
            return isBlank(json) ? Optional.empty() : Optional.of(objectMapper.readValue(json, ChatResponse.class));
        } catch (Exception e) { log.warn("读取请求幂等缓存失败 - conversationId: {}, requestId: {}", convId, rid, e); return Optional.empty(); }
    }

    public boolean isInFlight(String convId, String rid) { return !isBlank(convId) && !isBlank(rid) && inFlightResponses.containsKey(key(convId, rid)); }

    public void cacheCompletedResponse(ChatRequest req, ChatResponse res) {
        String rid = normalizeRequestId(req);
        if (rid != null && res != null && req.getConversationId() != null) cacheCompletedResponse(req.getConversationId(), rid, res);
    }

    private void cacheCompletedResponse(String convId, String rid, ChatResponse res) {
        try { redisTemplate.opsForValue().set(key(convId, rid), objectMapper.writeValueAsString(res), Duration.ofMinutes(responseTtlMinutes)); }
        catch (Exception e) { log.warn("写入请求幂等缓存失败 - conversationId: {}, requestId: {}", convId, rid, e); }
    }

    public String normalizeRequestId(ChatRequest req) { return (req == null || isBlank(req.getRequestId())) ? null : req.getRequestId().trim(); }
    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
    private static String key(String convId, String rid) { return RESPONSE_KEY_PREFIX + convId.length() + ":" + convId + ":" + rid; }
}
