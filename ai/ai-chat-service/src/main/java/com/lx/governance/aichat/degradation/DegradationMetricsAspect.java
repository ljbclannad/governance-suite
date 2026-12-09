package com.lx.governance.aichat.degradation;

import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.dto.StreamEvent;
import com.lx.governance.aichat.metrics.AiChatMetrics;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class DegradationMetricsAspect {
    private final SystemMetricsCollector metricsCollector;
    private final AiChatMetrics aiChatMetrics;

    @Around("execution(* com.lx.governance.aichat.service.AiChatService.handleChatRequest(..))")
    public Object collectMetrics(ProceedingJoinPoint joinPoint) throws Throwable {
        long start = System.currentTimeMillis();
        metricsCollector.incrementConcurrent();
        try {
            Object res = joinPoint.proceed();
            if (res instanceof CompletableFuture<?> future) {
                return future.whenComplete((r, ex) -> recordOutcome(start, ex != null || (r instanceof ChatResponse cr && !Boolean.TRUE.equals(cr.getSuccess()))));
            }
            recordOutcome(start, false);
            return res;
        } catch (Throwable e) {
            recordOutcome(start, true);
            throw e;
        }
    }

    @Around("execution(* com.lx.governance.aichat.service.AiChatStreamService.handleChatStreamRequest(..))")
    public Object collectStreamMetrics(ProceedingJoinPoint joinPoint) throws Throwable {
        try {
            Object result = joinPoint.proceed();
            if (!(result instanceof Flux<?> flux)) return result;
            long start = System.currentTimeMillis();
            AtomicBoolean subscribed = new AtomicBoolean(), completed = new AtomicBoolean(), hasErr = new AtomicBoolean();
            return flux.doOnSubscribe(s -> { subscribed.set(true); metricsCollector.incrementConcurrent(); })
                    .doOnNext(item -> {
                        if (item instanceof StreamEvent ev) {
                            if (ev.getType() == StreamEvent.EventType.ERROR) hasErr.set(true);
                            else if (ev.getType() == StreamEvent.EventType.DONE) completed.set(true);
                        }
                    })
                    .doOnError(ex -> { hasErr.set(true); aiChatMetrics.recordChatError(); })
                    .doFinally(sig -> {
                        if (subscribed.get()) recordOutcome(start, hasErr.get() || sig == SignalType.ON_ERROR || sig == SignalType.CANCEL || !completed.get());
                    });
        } catch (Throwable e) {
            metricsCollector.recordError();
            aiChatMetrics.recordChatError();
            throw e;
        }
    }

    private void recordOutcome(long start, boolean failed) {
        try {
            if (failed) { metricsCollector.recordError(); aiChatMetrics.recordChatError(); }
            else metricsCollector.recordRequest();
        } finally {
            metricsCollector.decrementConcurrent();
            metricsCollector.recordResponseTime(System.currentTimeMillis() - start);
        }
    }
}
