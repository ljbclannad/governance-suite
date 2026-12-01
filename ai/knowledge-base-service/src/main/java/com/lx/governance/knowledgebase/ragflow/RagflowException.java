package com.lx.governance.knowledgebase.ragflow;

/** 不携带远端响应体，避免错误传播暴露凭据或患者查询。 */
public class RagflowException extends RuntimeException {
    private final String code;
    private final boolean retryable;
    public RagflowException(String code, boolean retryable) {
        super(code);
        this.code = code;
        this.retryable = retryable;
    }
    public String code() { return code; }
    public boolean retryable() { return retryable; }
}
