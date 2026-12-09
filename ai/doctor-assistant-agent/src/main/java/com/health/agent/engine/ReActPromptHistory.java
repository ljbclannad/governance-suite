package com.health.agent.engine;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONException;
import com.alibaba.fastjson2.JSONObject;
import com.health.agent.model.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class ReActPromptHistory {
    static final String OBSERVATION_PREFIX = "Observation: ";

    private ReActPromptHistory() {}

    static List<Message> forModel(List<Message> history) {
        List<Message> messages = new ArrayList<>(history);
        boolean keptLatest = false;
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message msg = messages.get(i);
            if (!"user".equals(msg.getRole()) || msg.getContent() == null || !msg.getContent().startsWith(OBSERVATION_PREFIX)) {
                continue;
            }
            if (keptLatest) messages.set(i, compactObservation(msg));
            keptLatest = true;
        }
        return messages;
    }

    private static Message compactObservation(Message message) {
        String body = message.getContent().substring(OBSERVATION_PREFIX.length());
        if (!body.startsWith("{")) return message;
        try {
            JSONObject output = JSON.parseObject(body);
            Object data = output.get("data");
            if (!(output.get("toolName") instanceof String) || data == null
                    || !(output.get("stateUpdates") instanceof JSONObject updates)
                    || !(output.get("evidences") instanceof JSONArray evidences)) {
                return message;
            }
            List<String> dup = updates.entrySet().stream()
                    .filter(e -> Objects.equals(data, e.getValue())).map(Map.Entry::getKey).toList();
            if (!dup.isEmpty()) {
                dup.forEach(updates::remove);
                output.put("stateKeysReferencingData", dup);
            }
            for (Object entry : evidences) {
                if (entry instanceof JSONObject ev && Objects.equals(data, ev.get("payload"))) {
                    ev.remove("payload");
                    ev.put("payloadRef", "data");
                }
            }
            String compact = OBSERVATION_PREFIX + output.toJSONString();
            return compact.length() < message.getContent().length() ? Message.user(compact) : message;
        } catch (JSONException e) {
            return message;
        }
    }
}
