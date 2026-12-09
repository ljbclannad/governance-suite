package com.health.agent.controller;

import com.health.agent.exception.AgentException;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> handleStatus(ResponseStatusException ex) {
        return error(ex.getStatusCode(), "REQUEST_REJECTED", ex.getReason());
    }

    @ExceptionHandler(AgentException.class)
    public ResponseEntity<ErrorResponse> handleAgentException(AgentException e) {
        log.error("Agent异常: {}", e.getMessage(), e);
        return error(HttpStatus.BAD_REQUEST, "AGENT_ERROR", e.getMessage());
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResourceFound(NoResourceFoundException e) {
        log.warn("静态资源不存在: {} {}", e.getHttpMethod(), e.getResourcePath());
        return error(HttpStatus.NOT_FOUND, "NOT_FOUND", "请求资源不存在: " + e.getResourcePath());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleMethodArgumentNotValid(MethodArgumentNotValidException e) {
        FieldError fieldError = e.getBindingResult().getFieldErrors().stream().findFirst().orElse(null);
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                fieldError != null ? fieldError.getDefaultMessage() : "请求参数校验失败");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleException(Exception e) {
        log.error("系统异常", e);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "系统内部错误: " + e.getMessage());
    }

    private static ResponseEntity<ErrorResponse> error(HttpStatusCode status, String code, String message) {
        return ResponseEntity.status(status).body(ErrorResponse.builder().code(code).message(message).build());
    }

    @Data
    @Builder
    public static class ErrorResponse {
        private String code, message;
    }
}
