package com.lx.governance.aichat.controller;

import com.lx.governance.aichat.document.ChatHistoryDocument;
import com.lx.governance.aichat.service.ChatConversationAccess;
import com.lx.governance.aichat.service.ChatHistorySearchService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.function.Supplier;

@Slf4j
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatSearchController {

    private final ChatHistorySearchService searchService;

    @Value("${ai-chat.chat-history.search-enabled:true}")
    private boolean searchEnabled;

    @GetMapping("/search")
    public ResponseEntity<?> searchChatHistory(
            @RequestParam String customerId, @RequestParam String keyword,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size,
            HttpServletRequest caller) {
        String patientId = ChatConversationAccess.requirePatient(caller, customerId);
        return executeQuery(searchEnabled, "搜索功能未启用", keyword, "搜索关键词不能为空", size, 100, "搜索", () -> {
            var results = searchService.searchHistory(patientId, keyword, page, size);
            return new SearchResponse(results.getContent(), (int) results.getTotalElements());
        });
    }

    @GetMapping("/recommend")
    public ResponseEntity<?> recommendSimilarConversations(
            @RequestParam String customerId, @RequestParam String message,
            @RequestParam(defaultValue = "3") int size, HttpServletRequest caller) {
        String patientId = ChatConversationAccess.requirePatient(caller, customerId);
        return executeQuery(searchEnabled, "推荐功能未启用", message, "消息内容不能为空", size, 10, "推荐", () -> {
            List<ChatHistoryDocument> results = searchService.findSimilarConversations(patientId, message, size);
            return new SearchResponse(results, results.size());
        });
    }

    private ResponseEntity<?> executeQuery(boolean enabled, String disabledMsg, String query, String emptyMsg,
                                           int size, int maxSize, String action, Supplier<SearchResponse> supplier) {
        if (!enabled) return ResponseEntity.ok(new ErrorResponse(disabledMsg));
        if (query == null || query.trim().isEmpty()) return ResponseEntity.badRequest().body(new ErrorResponse(emptyMsg));
        if (size <= 0 || size > maxSize) return ResponseEntity.badRequest().body(new ErrorResponse("返回结果数量必须在 1-" + maxSize + " 之间"));
        try {
            return ResponseEntity.ok(supplier.get());
        } catch (Exception e) {
            log.error("{}失败", action, e);
            return ResponseEntity.internalServerError().body(new ErrorResponse(action + "失败: " + e.getMessage()));
        }
    }

    private record SearchResponse(List<ChatHistoryDocument> data, int total) {}
    private record ErrorResponse(String error) {}
}
