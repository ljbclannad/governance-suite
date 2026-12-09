package com.lx.governance.aichat.dto;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class SessionContext {
    public static final String UNKNOWN_INTENT = "unknown";
    private String conversationId, customerId, userId, groupId, tenantId, currentTopic, conversationPhase,
            userIntent, complexity, lastProcessedRequestId, lastTaskTriggerSummary, lastAgentReviewStatus, lastAgentExecutionPath;
    @Builder.Default private List<String> mentionedEntities = new ArrayList<>();
    @Builder.Default private Map<String, Object> extractedData = new HashMap<>();
    @Builder.Default private List<MessageSummary> recentSummaries = new ArrayList<>();
    @Builder.Default private List<String> pendingQuestions = new ArrayList<>();
    @Builder.Default private List<TaskTriggerReason> lastTaskTriggerReasons = new ArrayList<>();
    private Long sessionStartTime, lastUpdateTime, contextVersion, lastMessageAt, lastTaskTriggerAt, lastAgentPendingTaskId, lastAgentOutcomeAt;
    private Integer messageCount;
    private TaskTriggerRoute lastTaskTriggerRoute;
    private TaskType lastTaskType;
}
