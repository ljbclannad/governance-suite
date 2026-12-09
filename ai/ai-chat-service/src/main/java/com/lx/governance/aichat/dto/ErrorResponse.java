package com.lx.governance.aichat.dto;

import com.lx.governance.aichat.exception.ErrorCode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ErrorResponse {
    private Integer code;
    private String message, detail, path, traceId;
    private Long timestamp;

    public static ErrorResponse of(ErrorCode ec) { return of(ec.getCode(), ec.getMessage(), null); }
    public static ErrorResponse of(ErrorCode ec, String detail) { return of(ec.getCode(), ec.getMessage(), detail); }
    public static ErrorResponse of(int code, String message, String detail) {
        return builder().code(code).message(message).detail(detail).timestamp(System.currentTimeMillis()).build();
    }
}
