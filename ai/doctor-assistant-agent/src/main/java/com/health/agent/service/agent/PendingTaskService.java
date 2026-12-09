package com.health.agent.service.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.health.agent.learning.model.AgentRunOutcome;
import com.health.agent.learning.service.AgentOutcomeAttributionService;
import com.health.agent.learning.service.AgentOutcomeRecorder;
import com.health.agent.mapper.PendingTaskMapper;
import com.health.agent.model.PendingTask;
import com.health.agent.model.TaskStatus;
import com.lx.governance.agentplatform.runtime.ApprovalRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
public class PendingTaskService implements ApprovalRepository<PendingTask> {
    @Autowired
    private PendingTaskMapper taskMapper;
    @Autowired
    private AgentAuditService agentAuditService;
    @Autowired(required = false)
    private DoctorPlatformRunPersistenceService platformRunPersistenceService;
    @Autowired(required = false)
    private AgentOutcomeRecorder outcomeRecorder;
    @Autowired(required = false)
    private AgentOutcomeAttributionService attributionService;

    public PendingTask save(PendingTask task) {
        taskMapper.insert(task);
        log.info("创建待确认任务: taskId={}, tool={}, customerId={}", task.getId(), task.getToolName(), task.getCustomerId());
        return task;
    }

    public PendingTask getById(Long taskId) { return taskMapper.selectById(taskId); }

    public PendingTask findById(String approvalTaskId) {
        if (approvalTaskId == null || approvalTaskId.isBlank()) return null;
        try { return getById(Long.valueOf(approvalTaskId)); }
        catch (NumberFormatException e) { log.warn("无效的审批任务ID: {}", approvalTaskId); return null; }
    }

    public List<PendingTask> listPendingByDoctor(String doctorId) {
        return taskMapper.selectList(new LambdaQueryWrapper<PendingTask>()
                .eq(PendingTask::getDoctorId, doctorId).eq(PendingTask::getStatus, TaskStatus.PENDING.name())
                .orderByDesc(PendingTask::getCreatedAt));
    }

    public List<PendingTask> listBySession(String sessionId) {
        return taskMapper.selectList(new LambdaQueryWrapper<PendingTask>()
                .eq(PendingTask::getAgentSessionId, sessionId).orderByDesc(PendingTask::getCreatedAt));
    }

    public PendingTask approve(Long taskId, String reviewComment) {
        return review(taskId, TaskStatus.APPROVED, reviewComment, true, "批准");
    }

    public PendingTask reject(Long taskId, String reviewComment) {
        return review(taskId, TaskStatus.REJECTED, reviewComment, false, "拒绝");
    }

    private PendingTask review(Long taskId, TaskStatus status, String reviewComment, boolean accepted, String action) {
        PendingTask task = getById(taskId);
        if (task == null) { log.warn("任务不存在: {}", taskId); return null; }
        task.setStatus(status.name());
        task.setReviewComment(reviewComment);
        task.setReviewedAt(LocalDateTime.now());
        taskMapper.updateById(task);
        if (platformRunPersistenceService != null) platformRunPersistenceService.syncApprovalStatus(task);
        syncOutcomeReviewStatus(task, accepted, !accepted);
        agentAuditService.recordTaskReview(taskId, status.name(), reviewComment);
        log.info("{}任务: taskId={}, tool={}", action, taskId, task.getToolName());
        return task;
    }

    public int cleanExpiredTasks() {
        List<PendingTask> expired = taskMapper.selectList(new LambdaQueryWrapper<PendingTask>()
                .eq(PendingTask::getStatus, TaskStatus.PENDING.name()).lt(PendingTask::getExpireAt, LocalDateTime.now()));
        for (PendingTask task : expired) {
            task.setStatus(TaskStatus.EXPIRED.name());
            taskMapper.updateById(task);
        }
        log.info("清理过期任务: count={}", expired.size());
        return expired.size();
    }

    private void syncOutcomeReviewStatus(PendingTask task, boolean accepted, boolean rejected) {
        if (outcomeRecorder == null || task.getAgentSessionId() == null) return;
        outcomeRecorder.createOrUpdate(AgentRunOutcome.builder()
                .runId(task.getAgentSessionId()).sessionId(task.getAgentSessionId())
                .doctorId(task.getDoctorId()).customerId(task.getCustomerId())
                .manualReviewRequired(Boolean.TRUE).doctorAccepted(accepted)
                .doctorRejected(rejected).manualOverride(rejected).build());
        if (attributionService != null) attributionService.recompute(task.getAgentSessionId());
    }
}
