package com.health.agent.dto.kb;

import lombok.Data;

@Data
public class KbApiResponse<T> {
    private boolean success;
    private String code, message, traceId;
    private T data;
}
