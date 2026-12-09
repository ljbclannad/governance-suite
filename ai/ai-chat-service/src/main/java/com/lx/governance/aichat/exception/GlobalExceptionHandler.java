package com.lx.governance.aichat.exception;

import com.lx.governance.aichat.dto.ErrorResponse;
import jakarta.validation.ConstraintViolationException;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Void> handleMissingResource(NoResourceFoundException ex) {
        log.debug("静态资源不存在: {}", ex.getResourcePath());
        return ResponseEntity.notFound().build();
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Void> handleAccessError(ResponseStatusException ex) { return ResponseEntity.status(ex.getStatusCode()).build(); }

    @ExceptionHandler(AiChatException.class)
    public ResponseEntity<ErrorResponse> handleAiChatException(AiChatException ex) {
        log.error("业务异常: code={}, message={}, detail={}", ex.getErrorCode().getCode(), ex.getErrorCode().getMessage(), ex.getDetail(), ex);
        return error(mapToHttpStatus(ex.getErrorCode()), ex.getErrorCode(), ex.getDetail());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationException(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage()).collect(Collectors.joining("; "));
        log.warn("参数验证失败: {}", detail);
        return error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PARAMETER, detail);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolationException(ConstraintViolationException ex) {
        String detail = ex.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage()).collect(Collectors.joining("; "));
        log.warn("约束验证失败: {}", detail);
        return error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PARAMETER, detail);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgumentException(IllegalArgumentException ex) {
        log.warn("非法参数: {}", ex.getMessage());
        return error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PARAMETER, ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleException(Exception ex) {
        log.error("未知异常", ex);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.UNKNOWN_ERROR, "系统内部错误，请稍后重试");
    }

    private ResponseEntity<ErrorResponse> error(HttpStatus status, ErrorCode code, String detail) {
        ErrorResponse res = ErrorResponse.of(code, detail);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) res.setPath(attrs.getRequest().getRequestURI());
        return ResponseEntity.status(status).body(res);
    }

    private static HttpStatus mapToHttpStatus(ErrorCode errorCode) {
        int code = errorCode.getCode();
        if (code >= 1001 && code < 1100) return HttpStatus.BAD_REQUEST;
        if (code == 2001) return HttpStatus.CONFLICT;
        if (code == 2002 || code == 4001) return HttpStatus.NOT_FOUND;
        if (code >= 2003 && code < 2100) return HttpStatus.BAD_REQUEST;
        if (code >= 3000 && code < 4000) return HttpStatus.BAD_GATEWAY;
        return (code >= 7000 && code < 8000) ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
