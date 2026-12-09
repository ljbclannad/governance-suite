package com.health.agent.learning.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("agent_outcome_attribution")
public class AgentOutcomeAttributionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String runId, sessionId, scene, taskType, primaryCause, secondaryCausesJson, evidenceSummaryJson;
    private Double confidence;
    private LocalDateTime createdAt, updatedAt;
}
