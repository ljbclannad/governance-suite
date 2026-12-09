package com.lx.governance.aichat.controller;

import com.lx.governance.aichat.degradation.DegradationContext;
import com.lx.governance.aichat.degradation.DegradationLevel;
import com.lx.governance.aichat.degradation.DegradationManager;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.Map;

@RestController
@RequestMapping("/api/degradation")
@Slf4j
@RequiredArgsConstructor
public class DegradationController {

    private final DegradationManager degradationManager;

    @GetMapping("/status")
    public ResponseEntity<DegradationStatusResponse> getStatus() {
        DegradationContext ctx = degradationManager.getCurrentContext();
        DegradationStatusResponse r = new DegradationStatusResponse();
        r.setLevel(ctx.getLevel().name());
        r.setLevelName(ctx.getLevel().getName());
        r.setLevelDescription(ctx.getLevel().getDescription());
        r.setReason(ctx.getReason());
        r.setTriggerTime(ctx.getTriggerTime());
        r.setManualTrigger(ctx.isManualTrigger());
        r.setTriggeredBy(ctx.getTriggeredBy());
        r.setDegraded(ctx.getLevel().isDegraded());
        return ResponseEntity.ok(r);
    }

    @PostMapping("/manual")
    public ResponseEntity<Map<String, String>> manualDegrade(@RequestBody ManualDegradeRequest request) {
        log.info("手动触发降级 - level: {}, reason: {}, operator: {}", request.getLevel(), request.getReason(), request.getOperator());
        try {
            DegradationLevel level = DegradationLevel.valueOf(request.getLevel());
            if (!degradationManager.manualDegradeTo(level, request.getReason(), request.getOperator())) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "服务降级总开关已关闭"));
            }
            return ResponseEntity.ok(Map.of("message", "降级触发成功", "level", level.name()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "无效的降级级别: " + request.getLevel()));
        }
    }

    @PostMapping("/recover")
    public ResponseEntity<Map<String, String>> manualRecover(@RequestBody RecoverRequest request) {
        log.info("手动恢复服务 - operator: {}", request.getOperator());
        degradationManager.manualRecover(request.getOperator());
        return ResponseEntity.ok(Map.of("message", "服务已恢复正常"));
    }

    @GetMapping("/features")
    public ResponseEntity<Map<String, Boolean>> getFeatureAvailability() {
        return ResponseEntity.ok(Map.of(
                "recommendation", degradationManager.isFeatureEnabled("recommendation"),
                "memory", degradationManager.isFeatureEnabled("memory"),
                "fullContext", degradationManager.isFeatureEnabled("fullContext"),
                "basicContext", degradationManager.isFeatureEnabled("basicContext"),
                "aiApi", degradationManager.isFeatureEnabled("aiApi")));
    }

    @Getter @Setter
    public static class DegradationStatusResponse {
        private String level, levelName, levelDescription, reason, triggeredBy;
        private LocalDateTime triggerTime;
        private boolean manualTrigger, degraded;
    }

    @Getter @Setter
    public static class ManualDegradeRequest {
        private String level, reason, operator;
    }

    @Getter @Setter
    public static class RecoverRequest {
        private String operator;
    }
}
