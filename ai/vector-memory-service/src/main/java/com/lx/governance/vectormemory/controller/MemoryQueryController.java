package com.lx.governance.vectormemory.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.lx.governance.vectormemory.dto.MemoryResponseMessage;
import com.lx.governance.vectormemory.dto.MemoryRequestMessage;
import com.lx.governance.vectormemory.application.retrieval.MemoryQueryService;
import lombok.extern.slf4j.Slf4j;

/** 供聊天服务调用的内部记忆检索接口。 */
@Slf4j
@RestController
@RequestMapping("/internal/memories")
public class MemoryQueryController {
    private final MemoryQueryService queries;
    private final String token;

    public MemoryQueryController(MemoryQueryService queries,
            @Value("${ai-context.service-token:}") String token) {
        this.queries = queries;
        this.token = token;
    }

    @PostMapping("/search")
    public MemoryResponseMessage query(@RequestBody MemoryRequestMessage request,
            @RequestHeader(value = "X-AI-Context-Token", required = false) String suppliedToken,
            @RequestHeader(value = "X-Correlation-Id", required = false) String correlationId) {
        authorize(suppliedToken);
        MemoryResponseMessage response = new MemoryResponseMessage();
        response.setCorrelationId(correlationId);
        response.setTimestamp(System.currentTimeMillis());
        try {
            response.setData(queries.query(request));
            response.setSuccess(true);
            return response;
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        } catch (Exception ex) {
            log.error("记忆检索失败 - correlationId: {}", correlationId, ex);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "记忆检索暂不可用");
        }
    }

    private void authorize(String suppliedToken) {
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "内部服务凭据未配置");
        }
        if (suppliedToken == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "内部服务认证失败");
        }
    }
}
