package com.lx.governance.aichat.controller;

import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.service.AiChatService;
import com.lx.governance.aichat.service.ChatConversationAccess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/chat")
@Slf4j
@RequiredArgsConstructor
public class AiChatController {

    private final ChatConversationAccess access;
    private final AiChatService aiChatService;

    @PostMapping
    public CompletableFuture<ResponseEntity<ChatResponse>> chat(@RequestBody @Valid ChatRequest request, HttpServletRequest caller) {
        access.bind(request, caller);
        log.info("收到聊天请求 - groupId: {}", request.getGroupId());
        try {
            return aiChatService.handleChatRequest(request)
                    .thenApply(r -> r.getSuccess() ? ResponseEntity.ok(r) : ResponseEntity.status(500).body(r))
                    .exceptionally(ex -> errorEntity(request, ex));
        } catch (Exception e) {
            return CompletableFuture.completedFuture(errorEntity(request, e));
        }
    }

    private ResponseEntity<ChatResponse> errorEntity(ChatRequest request, Throwable ex) {
        log.error("聊天请求处理异常 - customerId: {}", request.getCustomerId(), ex);
        return ResponseEntity.status(500).body(ChatResponse.error("本轮对话未能完成，请稍后再试。"));
    }

    @GetMapping("/health")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("OK");
    }
}
