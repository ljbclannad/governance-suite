package com.health.agent.learning.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("agent_run_outcome")
public class AgentRunOutcomeEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String runId, sessionId, scene, taskType, customerId, doctorId, finalStatus, outcomeLabel, errorCode, errorMessage;
    private Boolean fallbackUsed, manualReviewRequired, manualOverride, doctorAccepted, doctorRejected, evidenceSufficient;
    private Integer toolErrorCount, retryCount;
    private Long durationMs;
    private LocalDateTime createdAt, updatedAt;
}
