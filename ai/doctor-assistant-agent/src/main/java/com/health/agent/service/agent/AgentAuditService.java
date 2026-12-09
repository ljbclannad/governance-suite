package com.health.agent.service.agent;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.health.agent.mapper.AgentExecutionLogMapper;
import com.health.agent.model.AgentExecutionLog;
import com.health.agent.model.AgentResult;
import com.health.agent.model.PendingTask;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class AgentAuditService {
    @Autowired
    private AgentExecutionLogMapper executionLogMapper;

    public void recordPendingTaskCreated(PendingTask task, String goal) {
        AgentExecutionLog log = base(task.getAgentSessionId(), task.getCustomerId(), task.getDoctorId(), goal, "PENDING_APPROVAL");
        log.setPendingTaskId(task.getId());
        log.setToolName(task.getToolName());
        log.setToolInputJson(task.getInputJson());
        log.setApprovalStatus(task.getStatus());
        log.setErrorMessage(task.getReason());
        executionLogMapper.insert(log);
    }

    public void recordTaskReview(Long taskId, String approvalStatus, String reviewComment) {
        List<AgentExecutionLog> logs = executionLogMapper.selectList(new LambdaQueryWrapper<AgentExecutionLog>()
                .eq(AgentExecutionLog::getPendingTaskId, taskId).orderByDesc(AgentExecutionLog::getCreatedAt).last("LIMIT 1"));
        if (logs.isEmpty()) return;
        AgentExecutionLog log = logs.get(0);
        log.setApprovalStatus(approvalStatus);
        log.setReviewComment(reviewComment);
        log.setReviewedAt(LocalDateTime.now());
        executionLogMapper.updateById(log);
    }

    public void recordToolExecution(String sessionId, String customerId, String doctorId, String goal,
                                    String toolName, String toolInputJson, String toolOutputJson,
                                    String approvalStatus, String resultStatus) {
        AgentExecutionLog log = base(sessionId, customerId, doctorId, goal, resultStatus);
        log.setToolName(toolName);
        log.setToolInputJson(toolInputJson);
        log.setToolOutputJson(toolOutputJson);
        log.setApprovalStatus(approvalStatus);
        executionLogMapper.insert(log);
    }

    public void recordSessionResult(String sessionId, String customerId, String doctorId, String goal,
                                    AgentResult result, int totalSteps, long latencyMs) {
        AgentExecutionLog log = base(sessionId, customerId, doctorId, goal, result.getStatus().name());
        log.setTotalSteps(totalSteps);
        log.setLatencyMs(latencyMs);
        log.setFinalAnswer(result.getFinalAnswer());
        log.setErrorMessage(result.getErrorMessage());
        log.setExecutionHistoryJson(JSON.toJSONString(result.getExecutionHistory()));
        executionLogMapper.insert(log);
    }

    public void recordSafetyBlock(String sessionId, String customerId, String doctorId, String goal,
                                  String category, String message, String evidenceJson) {
        AgentExecutionLog log = base(sessionId, customerId, doctorId, goal, "SAFETY_BLOCK");
        log.setToolName("medical_safety_rule");
        log.setToolInputJson(evidenceJson);
        log.setApprovalStatus(category);
        log.setErrorMessage(message);
        executionLogMapper.insert(log);
    }

    public void recordResumeContextUpdate(String sessionId, String customerId, String doctorId, String goal,
                                          String toolName, Map<String, Object> beforeSlots, Map<String, Object> afterSlots) {
        AgentExecutionLog log = base(sessionId, customerId, doctorId, goal, "RESUME_CONTEXT_UPDATED");
        log.setToolName(toolName);
        log.setToolInputJson(JSON.toJSONString(beforeSlots));
        log.setToolOutputJson(JSON.toJSONString(afterSlots));
        log.setErrorMessage(buildSlotDeltaSummary(beforeSlots, afterSlots));
        executionLogMapper.insert(log);
    }

    private AgentExecutionLog base(String sessionId, String customerId, String doctorId, String goal, String status) {
        AgentExecutionLog log = new AgentExecutionLog();
        log.setSessionId(sessionId);
        log.setCustomerId(customerId);
        log.setDoctorId(doctorId);
        log.setGoal(goal);
        log.setResultStatus(status);
        log.setCreatedAt(LocalDateTime.now());
        return log;
    }

    private String buildSlotDeltaSummary(Map<String, Object> beforeSlots, Map<String, Object> afterSlots) {
        Set<String> before = beforeSlots == null ? Set.of() : beforeSlots.keySet();
        Set<String> after = afterSlots == null ? Set.of() : afterSlots.keySet();
        List<String> added = after.stream().filter(s -> !before.contains(s)).toList();
        List<String> removed = before.stream().filter(s -> !after.contains(s)).toList();
        Set<String> shared = new LinkedHashSet<>(before);
        shared.retainAll(after);
        List<String> changed = shared.stream()
                .filter(s -> !Objects.equals(beforeSlots != null ? beforeSlots.get(s) : null, afterSlots != null ? afterSlots.get(s) : null))
                .toList();
        return "added=" + added + ", removed=" + removed + ", changed=" + changed;
    }
}
