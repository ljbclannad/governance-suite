package com.health.agent.service.agent;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.health.agent.mapper.AgentSessionMapper;
import com.health.agent.mapper.PendingTaskMapper;
import com.health.agent.model.AgentContext;
import com.health.agent.model.AgentSession;
import com.health.agent.model.Message;
import com.health.agent.model.PendingTask;
import com.health.agent.model.SessionStatus;
import com.health.agent.model.Step;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;

@Slf4j
@Service
public class AgentSessionService {
    @Autowired
    private AgentSessionMapper sessionMapper;
    @Autowired
    private PendingTaskMapper taskMapper;
    @Autowired(required = false)
    private ContextEvidenceRetentionService contextEvidenceRetentionService;

    public AgentSession createSession(String customerId, String doctorId, String goal) {
        return createSession(customerId, doctorId, goal, null);
    }

    public AgentSession createSession(String customerId, String doctorId, String goal, String conversationId) {
        LocalDateTime now = LocalDateTime.now();
        AgentContext context = AgentContext.initialize(customerId, doctorId, goal);
        AgentSession session = AgentSession.builder().conversationId(conversationId).customerId(customerId)
                .doctorId(doctorId).goal(goal).status(SessionStatus.RUNNING.name())
                .historyJson("[]").messagesJson("[]").contextJson(JSON.toJSONString(context))
                .currentStep(0).createdAt(now).updatedAt(now).build();
        sessionMapper.insert(session);
        log.info("创建会话: sessionId={}, customerId={}, goal={}", session.getId(), customerId, goal);
        return session;
    }

    public void updateSession(String sessionId, List<Step> history, List<Message> messages, int currentStep) {
        updateSession(sessionId, history, messages, AgentContext.empty(), currentStep);
    }

    public void updateSession(String sessionId, List<Step> history, List<Message> messages, AgentContext context, int currentStep) {
        mutateSession(sessionId, s -> {
            applyState(s, history, messages, context);
            s.setCurrentStep(currentStep);
        });
        log.debug("更新会话: sessionId={}, step={}", sessionId, currentStep);
    }

    public void pauseSession(String sessionId, List<Step> history, List<Message> messages) {
        pauseSession(sessionId, history, messages, AgentContext.empty());
    }

    public void pauseSession(String sessionId, List<Step> history, List<Message> messages, AgentContext context) {
        if (mutateSession(sessionId, s -> { s.setStatus(SessionStatus.PAUSED.name()); applyState(s, history, messages, context); })) {
            log.info("暂停会话: sessionId={}", sessionId);
        }
    }

    public void resumeSession(String sessionId) {
        if (mutateSession(sessionId, s -> s.setStatus(SessionStatus.RUNNING.name()))) {
            log.info("恢复会话: sessionId={}", sessionId);
        }
    }

    public void completeSession(String sessionId, List<Step> history) {
        completeSession(sessionId, history, null);
    }

    public void completeSession(String sessionId, List<Step> history, AgentContext context) {
        if (mutateSession(sessionId, s -> {
            s.setStatus(SessionStatus.COMPLETED.name());
            applyState(s, history, null, context);
            s.setCompletedAt(LocalDateTime.now());
        })) {
            log.info("完成会话: sessionId={}", sessionId);
        }
    }

    public void failSession(String sessionId, String errorMessage) {
        if (mutateSession(sessionId, s -> { s.setStatus(SessionStatus.FAILED.name()); s.setErrorMessage(errorMessage); })) {
            log.error("会话失败: sessionId={}, error={}", sessionId, errorMessage);
        }
    }

    public AgentSession getById(String sessionId) {
        try { return sessionMapper.selectById(Long.parseLong(sessionId)); }
        catch (NumberFormatException e) { log.error("无效的会话ID: {}", sessionId); return null; }
    }

    public PendingTask getPendingTask(Long taskId) { return taskMapper.selectById(taskId); }

    public List<AgentSession> listPendingByDoctor(String doctorId) {
        return sessionMapper.selectList(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getDoctorId, doctorId).eq(AgentSession::getStatus, SessionStatus.PAUSED.name())
                .orderByDesc(AgentSession::getCreatedAt));
    }

    public List<AgentSession> listByCustomer(String customerId, int limit) {
        return sessionMapper.selectList(new LambdaQueryWrapper<AgentSession>()
                .eq(AgentSession::getCustomerId, customerId).orderByDesc(AgentSession::getCreatedAt)
                .last("LIMIT " + limit));
    }

    private boolean mutateSession(String sessionId, Consumer<AgentSession> mutator) {
        AgentSession session = getById(sessionId);
        if (session == null) { log.warn("会话不存在: {}", sessionId); return false; }
        mutator.accept(session);
        session.setUpdatedAt(LocalDateTime.now());
        sessionMapper.updateById(session);
        return true;
    }

    private void applyState(AgentSession s, List<Step> history, List<Message> messages, AgentContext context) {
        s.setHistoryJson(JSON.toJSONString(history));
        if (messages != null) s.setMessagesJson(JSON.toJSONString(messages));
        if (context != null) {
            AgentContext retained = contextEvidenceRetentionService == null ? context : contextEvidenceRetentionService.retainForPersistence(context);
            s.setContextJson(JSON.toJSONString(retained));
        }
    }
}
