package com.lx.governance.aichat.degradation;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class SystemMetricsCollector {
    private static final String VECTOR_MEMORY_SERVICE_NAME = "vector-memory-service";
    private final RedisTemplate<String, Object> redisTemplate;
    private final DiscoveryClient discoveryClient;
    private final AtomicInteger concurrentRequests = new AtomicInteger();
    private final AtomicLong totalRequests = new AtomicLong(), errorRequests = new AtomicLong(),
            totalResponseTime = new AtomicLong(), responseTimeCount = new AtomicLong();
    private final OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
    private final MemoryMXBean memoryBean = ManagementFactory.getMemoryMXBean();

    public DegradationContext.SystemMetrics collect() {
        long total = totalRequests.get(), rtCount = responseTimeCount.get();
        return DegradationContext.SystemMetrics.builder()
                .cpuUsage(getCpuUsage()).memoryUsage(getMemoryUsage())
                .concurrentRequests(concurrentRequests.get())
                .errorRate(total == 0 ? 0.0 : (errorRequests.get() * 100.0) / total)
                .avgResponseTime(rtCount == 0 ? 0L : totalResponseTime.get() / rtCount)
                .aiApiAvailable(true).memoryServiceAvailable(checkMemoryServiceAvailable()).redisAvailable(checkRedisAvailable())
                .build();
    }

    public void incrementConcurrent() { concurrentRequests.incrementAndGet(); }
    public void decrementConcurrent() { concurrentRequests.decrementAndGet(); }
    public void recordRequest() { totalRequests.incrementAndGet(); }
    public void recordError() { totalRequests.incrementAndGet(); errorRequests.incrementAndGet(); }
    public void recordResponseTime(long rt) { totalResponseTime.addAndGet(rt); responseTimeCount.incrementAndGet(); }
    public void resetStatistics() {
        totalRequests.set(0); errorRequests.set(0); totalResponseTime.set(0); responseTimeCount.set(0);
    }

    private Double getCpuUsage() {
        try {
            double load = osBean.getSystemLoadAverage();
            if (load < 0) return osBean instanceof com.sun.management.OperatingSystemMXBean sun ? sun.getProcessCpuLoad() * 100 : 0.0;
            return (load / osBean.getAvailableProcessors()) * 100;
        } catch (Exception e) { log.error("获取 CPU 使用率失败", e); return 0.0; }
    }

    private Double getMemoryUsage() {
        try {
            long max = memoryBean.getHeapMemoryUsage().getMax();
            return max <= 0 ? 0.0 : (memoryBean.getHeapMemoryUsage().getUsed() * 100.0) / max;
        } catch (Exception e) { log.error("获取内存使用率失败", e); return 0.0; }
    }

    private Boolean checkMemoryServiceAvailable() {
        try {
            List<ServiceInstance> list = discoveryClient.getInstances(VECTOR_MEMORY_SERVICE_NAME);
            return list != null && !list.isEmpty();
        } catch (Exception e) { log.error("从注册中心获取记忆服务实例失败: serviceName={}", VECTOR_MEMORY_SERVICE_NAME, e); return false; }
    }

    private Boolean checkRedisAvailable() {
        try { redisTemplate.opsForValue().get("health:check"); return true; }
        catch (Exception e) { log.error("Redis 健康检查失败", e); return false; }
    }
}
