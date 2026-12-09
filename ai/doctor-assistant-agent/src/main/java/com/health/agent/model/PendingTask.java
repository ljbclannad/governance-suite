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
@TableName("agent_pending_task")
public class PendingTask {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String agentSessionId, customerId, doctorId, toolName, toolDescription,
            inputJson, reason, status, reviewComment;
    private LocalDateTime reviewedAt, createdAt, expireAt;
}
