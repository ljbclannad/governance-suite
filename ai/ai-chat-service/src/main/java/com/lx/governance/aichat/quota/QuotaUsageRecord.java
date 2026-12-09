package com.lx.governance.aichat.quota;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuotaUsageRecord {
    private Long id;
    private String customerId;
    private String conversationId;
    private String messageId;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private LocalDateTime usageTime;
    private String quotaType;
    private String remark;
}
