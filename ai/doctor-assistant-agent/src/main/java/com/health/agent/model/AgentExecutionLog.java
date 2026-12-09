package com.health.agent.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("agent_execution_log")
public class AgentExecutionLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String sessionId, customerId, doctorId, goal, resultStatus, finalAnswer,
            toolName, toolInputJson, toolOutputJson, approvalStatus, reviewComment,
            errorMessage, executionHistoryJson;
    private Long pendingTaskId, latencyMs;
    private Integer totalSteps, tokensUsed;
    private LocalDateTime reviewedAt, createdAt;
}
