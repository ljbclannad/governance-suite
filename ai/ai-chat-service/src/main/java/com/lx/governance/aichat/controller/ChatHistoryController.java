package com.lx.governance.aichat.controller;

import com.lx.governance.aichat.dto.ConversationHistoryResponseDTO;
import com.lx.governance.aichat.dto.ConversationSummaryDTO;
import com.lx.governance.aichat.service.ChatConversationAccess;
import com.lx.governance.aichat.service.ChatHistoryService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/chat/conversations")
@RequiredArgsConstructor
public class ChatHistoryController {

    private final ChatHistoryService chatHistoryService;

    @GetMapping
    public ResponseEntity<List<ConversationSummaryDTO>> listConversations(
            @RequestParam String customerId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, HttpServletRequest caller) {
        return ResponseEntity.ok(chatHistoryService.listConversations(
                ChatConversationAccess.requirePatient(caller, customerId), page, size));
    }

    @GetMapping("/{conversationId}/messages")
    public ResponseEntity<ConversationHistoryResponseDTO> getConversationHistory(
            @RequestParam String customerId, @PathVariable String conversationId, HttpServletRequest caller) {
        return ResponseEntity.ok(chatHistoryService.getConversationHistory(
                ChatConversationAccess.requirePatient(caller, customerId), conversationId));
    }
}
