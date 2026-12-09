package com.health.agent.engine;

import com.alibaba.fastjson2.JSON;
import com.health.agent.exception.AgentException;
import com.health.agent.model.ActionDecision;
import com.health.agent.model.StructuredFinalAnswer;
import com.health.agent.model.ThoughtResult;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class ReActResponseParser {
    public ThoughtResult parse(String response) {
        AgentResponse p;
        try { p = JSON.parseObject(stripCodeFence(response), AgentResponse.class); }
        catch (Exception e) { throw new AgentException("协议解析失败：响应不是合法 JSON"); }
        if (p == null) throw new AgentException("协议解析失败：响应为空");
        if (!"v1".equals(p.protocolVersion)) throw new AgentException("协议校验失败：protocolVersion 必须为 v1");
        if (p.thinking == null || p.thinking.isBlank()) throw new AgentException("协议校验失败：thinking 不能为空");
        String thinking = p.thinking.trim();
        if (p.finished) {
            if (p.action != null) throw new AgentException("协议校验失败：finished=true 时不能包含 action");
            if (p.finalAnswer == null || p.finalAnswer.getSummary() == null || p.finalAnswer.getSummary().isBlank()) {
                throw new AgentException("协议校验失败：finished=true 时 finalAnswer 不能为空");
            }
            return ThoughtResult.finished(thinking, p.finalAnswer);
        }
        if (p.finalAnswer != null) throw new AgentException("协议校验失败：finished=false 时不能包含 finalAnswer");
        if (p.action == null) throw new AgentException("协议校验失败：finished=false 时必须包含 action");
        if (p.action.toolName == null || p.action.toolName.isBlank()) throw new AgentException("协议校验失败：action.toolName 不能为空");
        if (p.action.input == null) throw new AgentException("协议校验失败：action.input 不能为空");
        String reason = (p.action.reason != null && !p.action.reason.isBlank()) ? p.action.reason
                : (thinking.length() <= 100 ? thinking : thinking.substring(0, 100) + "...");
        return ThoughtResult.continueWith(thinking, ActionDecision.builder()
                .toolName(p.action.toolName.trim()).input(p.action.input).reason(reason).build());
    }

    private String stripCodeFence(String response) {
        String trimmed = response == null ? "" : response.trim();
        if (trimmed.startsWith("```")) {
            int start = trimmed.indexOf('\n'), end = trimmed.lastIndexOf("```");
            if (start > 0 && end > start) return trimmed.substring(start + 1, end).trim();
        }
        return trimmed;
    }

    private static class AgentResponse {
        public String protocolVersion, thinking;
        public boolean finished;
        public StructuredFinalAnswer finalAnswer;
        public ActionPayload action;
    }

    private static class ActionPayload {
        public String toolName, reason;
        public Map<String, Object> input;
    }
}
