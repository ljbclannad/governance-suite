package com.health.agent.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("agent_session")
public class AgentSession {
    @TableId(type = IdType.ASSIGN_ID)
    private String id;
    private String customerId, conversationId, doctorId, goal, status,
            historyJson, messagesJson, contextJson, finalAnswer, errorMessage;
    private Integer currentStep;
    private LocalDateTime createdAt, updatedAt, completedAt;
}
