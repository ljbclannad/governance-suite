package com.health.agent.learning.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("agent_run_strategy_snapshot")
public class AgentRunStrategySnapshotEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String runId, sessionId, scene, taskType, promptVersion, selectorVersion, selectedAgentIdsJson,
            selectionMode, toolCatalogVersion, toolSequenceJson, memoryProfileJson, degradationLevel;
    private Integer memoryRetrievalCount, timeoutMillis;
    private Boolean memoryRerankApplied, parallelEnabled, fallbackAllowed, patientVisibleOnly;
    private LocalDateTime createdAt, updatedAt;
}
