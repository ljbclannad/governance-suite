package com.health.agent.service.tool;

import com.health.agent.mapper.FollowUpTaskMapper;
import com.health.agent.model.FollowUpTask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
public class FollowUpTaskService {
    @Autowired
    private FollowUpTaskMapper followUpTaskMapper;

    public FollowUpTask createTask(String customerId, String taskDescription, LocalDate dueDate, String createdBy) {
        String taskId = "FT" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        FollowUpTask task = FollowUpTask.builder().taskId(taskId).customerId(customerId)
                .taskDescription(taskDescription).dueDate(dueDate).status(FollowUpTask.TaskStatusEnum.PENDING)
                .createdBy(createdBy).createdAt(LocalDateTime.now()).build();
        followUpTaskMapper.insert(task);
        log.info("创建随访任务成功: taskId={}, customerId={}", taskId, customerId);
        return task;
    }

    public FollowUpTask getByTaskId(String taskId) { return followUpTaskMapper.findByTaskId(taskId); }
    public List<FollowUpTask> getTasksByCustomerId(String customerId, int limit) { return followUpTaskMapper.findByCustomerId(customerId, limit); }
    public List<FollowUpTask> getPendingTasks(String customerId) { return followUpTaskMapper.findByCustomerIdAndStatus(customerId, "PENDING"); }

    public void completeTask(String taskId, String notes) {
        updateStatus(taskId, FollowUpTask.TaskStatusEnum.COMPLETED, notes, true, "完成");
    }

    public void cancelTask(String taskId, String notes) {
        updateStatus(taskId, FollowUpTask.TaskStatusEnum.CANCELLED, notes, false, "取消");
    }

    private void updateStatus(String taskId, FollowUpTask.TaskStatusEnum status, String notes, boolean completed, String label) {
        FollowUpTask task = followUpTaskMapper.findByTaskId(taskId);
        if (task == null) return;
        task.setStatus(status);
        if (completed) task.setCompletedAt(LocalDateTime.now());
        if (notes != null) task.setNotes(notes);
        followUpTaskMapper.updateById(task);
        log.info("{}随访任务: taskId={}", label, taskId);
    }
}
