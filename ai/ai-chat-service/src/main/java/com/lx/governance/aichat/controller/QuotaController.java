package com.lx.governance.aichat.controller;

import com.lx.governance.aichat.quota.*;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/quota")
@Slf4j
@RequiredArgsConstructor
public class QuotaController {

    private final QuotaService quotaService;

    @GetMapping("/{customerId}")
    public ResponseEntity<UserQuota> getQuota(@PathVariable String customerId) {
        return ResponseEntity.ok(quotaService.getUserQuota(customerId));
    }

    @GetMapping("/{customerId}/usage")
    public ResponseEntity<List<QuotaUsageRecord>> getUsageHistory(
            @PathVariable String customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime) {
        return ResponseEntity.ok(quotaService.getUsageHistory(customerId,
                startTime != null ? startTime : LocalDateTime.now().minusDays(7),
                endTime != null ? endTime : LocalDateTime.now()));
    }

    @GetMapping("/{customerId}/statistics")
    public ResponseEntity<QuotaStatistics> getStatistics(
            @PathVariable String customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime) {
        return ResponseEntity.ok(quotaService.getStatistics(customerId,
                startTime != null ? startTime : LocalDateTime.now().minusDays(7),
                endTime != null ? endTime : LocalDateTime.now()));
    }

    @PutMapping("/{customerId}")
    public ResponseEntity<Map<String, String>> updateQuota(@PathVariable String customerId, @RequestBody UpdateQuotaRequest request) {
        quotaService.updateQuota(customerId, QuotaType.fromCode(request.getQuotaType()), request.getQuotaLimit());
        return ResponseEntity.ok(Map.of("message", "配额更新成功"));
    }

    @PostMapping("/{customerId}/reset")
    public ResponseEntity<UserQuota> resetQuota(@PathVariable String customerId) {
        return ResponseEntity.ok(quotaService.resetQuota(quotaService.getUserQuota(customerId)));
    }

    @PostMapping("/{customerId}/default")
    public ResponseEntity<UserQuota> createDefaultQuota(@PathVariable String customerId) {
        return ResponseEntity.ok(quotaService.createDefaultQuota(customerId));
    }

    @Getter @Setter
    public static class UpdateQuotaRequest {
        private String quotaType;
        private Integer quotaLimit;
    }
}
