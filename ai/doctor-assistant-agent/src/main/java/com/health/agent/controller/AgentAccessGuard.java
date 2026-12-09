package com.health.agent.controller;

import com.health.agent.exception.AgentException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class AgentAccessGuard {
    private final Clock clock;
    private final Map<String, Deque<Long>> requestWindows = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> patientTaskRequestWindows = new ConcurrentHashMap<>();
    private final PermitPool ssePool = new PermitPool();
    private final PermitPool patientTaskPool = new PermitPool();

    @Value("${agent.access.max-requests-per-minute:30}")
    private int maxRequestsPerMinute;
    @Value("${agent.access.max-sse-connections:32}")
    private int maxSseConnections;
    @Value("${agent.access.max-patient-task-requests-per-minute:60}")
    private int maxPatientTaskRequestsPerMinute;
    @Value("${agent.access.max-concurrent-patient-tasks:8}")
    private int maxConcurrentPatientTasks;

    public AgentAccessGuard() {
        this(Clock.systemUTC());
    }

    AgentAccessGuard(Clock clock) {
        this.clock = clock;
    }

    public AccessPermit acquire(String doctorId, boolean sse) {
        enforceLimit(requestWindows, doctorId, "anonymous", maxRequestsPerMinute,
                "RATE_LIMITED: 当前医生请求过于频繁，请稍后重试");
        if (!sse) return AccessPermit.NOOP;
        return acquirePermit(ssePool.get(maxSseConnections), "SSE_CONNECTION_LIMIT: 当前流式连接数已达到上限");
    }

    public AccessPermit acquirePatientTask(String customerId) {
        enforceLimit(patientTaskRequestWindows, customerId, "anonymous-patient", maxPatientTaskRequestsPerMinute,
                "PATIENT_TASK_RATE_LIMITED: 当前患者任务请求过于频繁，请稍后再试");
        return acquirePermit(patientTaskPool.get(maxConcurrentPatientTasks),
                "PATIENT_TASK_OVERLOADED: 当前患者任务分析负载较高，请稍后再试");
    }

    private AccessPermit acquirePermit(Semaphore sem, String errorMsg) {
        if (!sem.tryAcquire()) throw new AgentException(errorMsg);
        return new AccessPermit(sem);
    }

    private void enforceLimit(Map<String, Deque<Long>> windows, String id, String fallbackKey, int limit, String error) {
        String key = id == null || id.isBlank() ? fallbackKey : id;
        long now = clock.millis();
        long cutoff = now - 60_000L;
        Deque<Long> ts = windows.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (ts) {
            while (!ts.isEmpty() && ts.peekFirst() < cutoff) ts.removeFirst();
            if (ts.size() >= limit) throw new AgentException(error);
            ts.addLast(now);
        }
    }

    private static final class PermitPool {
        private int size = 1;
        private Semaphore semaphore = new Semaphore(1);

        synchronized Semaphore get(int limit) {
            int desired = Math.max(1, limit);
            if (size != desired) {
                semaphore = new Semaphore(desired);
                size = desired;
            }
            return semaphore;
        }
    }

    public static class AccessPermit implements AutoCloseable {
        private static final AccessPermit NOOP = new AccessPermit(null);
        private final Semaphore semaphore;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private AccessPermit(Semaphore semaphore) {
            this.semaphore = semaphore;
        }

        public void release() {
            if (semaphore != null && released.compareAndSet(false, true)) semaphore.release();
        }

        @Override
        public void close() {
            release();
        }
    }
}
