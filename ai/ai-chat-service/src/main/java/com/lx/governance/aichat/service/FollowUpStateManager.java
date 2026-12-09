package com.lx.governance.aichat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.config.ProfileCompletionProperties;
import com.lx.governance.aichat.dto.FollowUpState;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class FollowUpStateManager {
    private static final String STATE_KEY_PREFIX = "ai:followup:state:";
    private static final long STATE_TTL_MINUTES = 30;

    private final RedisTemplate<String, String> redisTemplate;
    private final ProfileCompletionProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public boolean shouldStopFollowUp(String conversationId) {
        FollowUpState state = getState(conversationId);
        if (state == null) return false;
        if (state.getCurrentRound() >= properties.getFollowUp().getMaxRounds()) {
            log.info("达到最大追问轮数，停止追问: conversationId={}, round={}", conversationId, state.getCurrentRound());
            return true;
        }
        long elapsed = System.currentTimeMillis() - state.getFirstFollowUpTime();
        if (elapsed > properties.getFollowUp().getTimeoutMinutes() * 60 * 1000L) {
            log.info("追问超时，停止追问: conversationId={}, elapsed={}ms", conversationId, elapsed);
            return true;
        }
        if (state.isCompleted()) {
            log.info("追问已完成: conversationId={}", conversationId);
            return true;
        }
        return false;
    }

    public void recordFollowUp(String conversationId, List<String> questions, List<String> fieldPaths) {
        FollowUpState state = getState(conversationId);
        if (state == null) {
            state = FollowUpState.builder().conversationId(conversationId).currentRound(1)
                    .askedQuestions(new ArrayList<>()).askedFieldPaths(new HashSet<>())
                    .firstFollowUpTime(System.currentTimeMillis()).completed(false).build();
        } else {
            state.setCurrentRound(state.getCurrentRound() + 1);
        }
        state.getAskedQuestions().addAll(questions);
        if (fieldPaths != null) state.getAskedFieldPaths().addAll(fieldPaths);
        state.setLastFollowUpTime(System.currentTimeMillis());
        saveState(state);
        log.info("记录追问状态: conversationId={}, round={}, questions={}", conversationId, state.getCurrentRound(), questions.size());
    }

    public void markCompleted(String conversationId) {
        FollowUpState state = getState(conversationId);
        if (state != null) {
            state.setCompleted(true);
            saveState(state);
            log.info("标记追问完成: conversationId={}", conversationId);
        }
    }

    public boolean hasAskedField(String conversationId, String fieldPath) {
        FollowUpState state = getState(conversationId);
        return state != null && state.getAskedFieldPaths().contains(fieldPath);
    }

    private FollowUpState getState(String conversationId) {
        try {
            String json = redisTemplate.opsForValue().get(STATE_KEY_PREFIX + conversationId);
            return json == null ? null : objectMapper.readValue(json, FollowUpState.class);
        } catch (Exception e) {
            log.error("获取追问状态失败: conversationId={}", conversationId, e);
            return null;
        }
    }

    private void saveState(FollowUpState state) {
        String key = STATE_KEY_PREFIX + state.getConversationId();
        try {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(state), STATE_TTL_MINUTES, TimeUnit.MINUTES);
            log.debug("保存追问状态到Redis: key={}", key);
        } catch (Exception e) {
            log.error("保存追问状态失败: conversationId={}", state.getConversationId(), e);
        }
    }
}
