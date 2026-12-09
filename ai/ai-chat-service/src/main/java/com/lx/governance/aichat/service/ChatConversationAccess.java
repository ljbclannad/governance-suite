package com.lx.governance.aichat.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.dto.ChatRequest;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class ChatConversationAccess {
    private final JdbcTemplate jdbc;
    private final RedisTemplate<String, String> redis;
    private final ObjectMapper mapper;

    public void bind(ChatRequest request, HttpServletRequest caller) {
        boolean guest = caller.getUserPrincipal() == null && isBlank(request.getCustomerId());
        String owner = guest ? "visitor-" + UUID.nameUUIDFromBytes(caller.getSession().getId().getBytes(StandardCharsets.UTF_8))
                : requirePatient(caller, request.getCustomerId());
        request.setVerifiedPatient(!guest);
        request.setCustomerId(owner);
        request.setUserId(owner);
        boolean supplied = !isBlank(request.getConversationId());
        if (!supplied) {
            UUID id = isBlank(request.getRequestId()) ? UUID.randomUUID()
                    : UUID.nameUUIDFromBytes((owner + "\n" + request.getRequestId()).getBytes(StandardCharsets.UTF_8));
            request.setConversationId(id.toString());
        }
        String conv = validateConversationId(request.getConversationId());
        var owners = owners(conv);
        if (owners.isEmpty()) {
            if (supplied) checkLegacyContext(conv, owner);
            jdbc.update("""
                    INSERT INTO ai_chat_conversation_owner (conversation_id, customer_id) VALUES (?, ?)
                    ON DUPLICATE KEY UPDATE conversation_id = conversation_id
                    """, conv, owner);
            owners = owners(conv);
        }
        if (owners.size() != 1 || !owner.equals(owners.get(0))) throw denied();
    }

    public void requireOwnedConversation(String conversation, String owner) {
        var owners = owners(validateConversationId(conversation));
        if (owners.size() != 1 || !owner.equals(owners.get(0))) throw denied();
    }

    private List<String> owners(String conversation) {
        return jdbc.queryForList("SELECT customer_id FROM ai_chat_conversation_owner WHERE conversation_id = ?", String.class, conversation);
    }

    private void checkLegacyContext(String conversation, String owner) {
        String json = redis.opsForValue().get("ai:session:context:" + conversation);
        if (json == null) return;
        try {
            if (!owner.equals(mapper.readTree(json).path("customerId").asText())) throw denied();
        } catch (JsonProcessingException ex) { throw denied(); }
    }

    public static String requirePatient(HttpServletRequest caller, String claimed) {
        if (caller.getUserPrincipal() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录患者账号");
        String subject = caller.getUserPrincipal().getName();
        if (!caller.isUserInRole("PATIENT") || isBlank(subject) || subject.length() > 64
                || !subject.equals(subject.strip()) || subject.startsWith("visitor-")
                || (!isBlank(claimed) && !subject.equals(claimed))) throw denied();
        return subject;
    }

    private static String validateConversationId(String conv) {
        if (isBlank(conv) || conv.length() > 128 || !conv.equals(conv.strip())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "会话编号格式无效");
        }
        return conv;
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }
    private static ResponseStatusException denied() { return new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问此患者或会话"); }
}
