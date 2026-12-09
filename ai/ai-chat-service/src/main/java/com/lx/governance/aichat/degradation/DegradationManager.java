package com.lx.governance.aichat.degradation;

import com.lx.governance.aichat.metrics.AiChatMetrics;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class DegradationManager {
    private final DegradationProperties properties;
    private final AiChatMetrics metrics;
    private final AtomicReference<DegradationContext> currentContext = new AtomicReference<>(
            DegradationContext.builder().level(DegradationLevel.NORMAL).reason("系统正常")
                    .triggerTime(LocalDateTime.now()).manualTrigger(false).build());
    private volatile int recoveryCounter;

    public DegradationLevel getCurrentLevel() { return currentContext.get().getLevel(); }
    public DegradationContext getCurrentContext() { return currentContext.get(); }
    public boolean isDegraded() { return getCurrentLevel().isDegraded(); }

    public boolean isFeatureEnabled(String feature) {
        if (!properties.isEnabled()) return true;
        DegradationLevel level = getCurrentLevel();
        return switch (feature) {
            case "recommendation" -> level == DegradationLevel.NORMAL;
            case "memory" -> level == DegradationLevel.NORMAL || level == DegradationLevel.LIGHT;
            case "fullContext" -> level.getLevel() <= DegradationLevel.MEDIUM.getLevel();
            case "basicContext" -> level.getLevel() < DegradationLevel.CRITICAL.getLevel();
            case "aiApi" -> level != DegradationLevel.CIRCUIT_BREAK;
            default -> true;
        };
    }

    public void autoDecideDegradationLevel(DegradationContext.SystemMetrics sysMetrics) {
        if (!properties.isEnabled() || !properties.isAutoEnabled()) return;
        DegradationLevel current = getCurrentLevel(), target = calculateTargetLevel(sysMetrics);
        if (target == current) return;
        if (target.isMoreSevereThan(current)) {
            degradeTo(target, buildReason(target, sysMetrics), false, null, sysMetrics);
        } else if (++recoveryCounter >= properties.getRecovery().getDurationSeconds() / properties.getCheckIntervalSeconds()) {
            degradeTo(target, "系统负载恢复: " + describeMetrics(sysMetrics), false, null, sysMetrics);
        }
    }

    public boolean manualDegradeTo(DegradationLevel level, String reason, String operator) {
        if (!properties.isEnabled()) return false;
        degradeTo(level, reason, true, operator, null);
        return true;
    }

    public void manualRecover(String operator) { degradeTo(DegradationLevel.NORMAL, "手动恢复", true, operator, null); }

    private void degradeTo(DegradationLevel level, String reason, boolean manual, String operator,
            DegradationContext.SystemMetrics sysMetrics) {
        DegradationLevel oldLevel = getCurrentLevel();
        currentContext.set(DegradationContext.builder().level(level).reason(reason).triggerTime(LocalDateTime.now())
                .metrics(sysMetrics).manualTrigger(manual).triggeredBy(operator).build());
        recoveryCounter = 0;
        if (oldLevel != level) {
            log.warn("服务降级级别变更: {} -> {}, 原因: {}, 手动触发: {}, 操作者: {}",
                    oldLevel.getName(), level.getName(), reason, manual, operator);
            metrics.recordDegradationTrigger();
            metrics.updateDegradationLevel(level.getLevel());
        }
    }

    private DegradationLevel calculateTargetLevel(DegradationContext.SystemMetrics m) {
        if (Boolean.FALSE.equals(m.getAiApiAvailable())) return DegradationLevel.CIRCUIT_BREAK;
        if (Boolean.FALSE.equals(m.getRedisAvailable())) return DegradationLevel.CRITICAL;
        if (Boolean.FALSE.equals(m.getMemoryServiceAvailable())) return DegradationLevel.MEDIUM;
        var t = properties.getThresholds();
        double factor = getCurrentLevel().isDegraded() ? properties.getRecovery().getFactor() : 1.0;
        if (exceeds(m, t.getCircuitBreak(), factor)) return DegradationLevel.CIRCUIT_BREAK;
        if (exceeds(m, t.getCritical(), factor)) return DegradationLevel.CRITICAL;
        if (exceeds(m, t.getHeavy(), factor)) return DegradationLevel.HEAVY;
        if (exceeds(m, t.getMedium(), factor)) return DegradationLevel.MEDIUM;
        return exceeds(m, t.getLight(), factor) ? DegradationLevel.LIGHT : DegradationLevel.NORMAL;
    }

    private static boolean exceeds(DegradationContext.SystemMetrics m, DegradationProperties.LevelThreshold t, double f) {
        return over(m.getCpuUsage(), t.getCpuUsage(), f) || over(m.getMemoryUsage(), t.getMemoryUsage(), f)
                || over(m.getConcurrentRequests(), t.getConcurrentRequests(), f) || over(m.getErrorRate(), t.getErrorRate(), f)
                || over(m.getAvgResponseTime(), t.getAvgResponseTime(), f);
    }

    private static boolean over(Number val, Number limit, double factor) {
        return val != null && limit != null && val.doubleValue() > limit.doubleValue() * factor;
    }

    private static String describeMetrics(DegradationContext.SystemMetrics m) {
        return String.format("CPU=%.1f%%, Memory=%.1f%%, Concurrent=%d, ErrorRate=%.1f%%, AvgRT=%dms, AiApi=%s, MemoryService=%s, Redis=%s",
                m.getCpuUsage() != null ? m.getCpuUsage() : 0.0, m.getMemoryUsage() != null ? m.getMemoryUsage() : 0.0,
                m.getConcurrentRequests() != null ? m.getConcurrentRequests() : 0, m.getErrorRate() != null ? m.getErrorRate() : 0.0,
                m.getAvgResponseTime() != null ? m.getAvgResponseTime() : 0L,
                m.getAiApiAvailable(), m.getMemoryServiceAvailable(), m.getRedisAvailable());
    }

    private static String buildReason(DegradationLevel target, DegradationContext.SystemMetrics m) {
        String prefix = switch (target) {
            case CIRCUIT_BREAK -> Boolean.FALSE.equals(m.getAiApiAvailable()) ? "AI API 不可用" : "系统负载过高";
            case CRITICAL -> Boolean.FALSE.equals(m.getRedisAvailable()) ? "Redis 不可用" : "系统负载过高";
            case MEDIUM -> Boolean.FALSE.equals(m.getMemoryServiceAvailable()) ? "记忆服务不可用" : "系统负载过高";
            default -> "系统负载过高";
        };
        return prefix + ": " + describeMetrics(m);
    }
}
