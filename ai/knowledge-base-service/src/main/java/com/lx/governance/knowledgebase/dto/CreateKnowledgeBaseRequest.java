package com.lx.governance.knowledgebase.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CreateKnowledgeBaseRequest {
    @NotBlank(message = "requestKey 不能为空，重试须复用同一值")
    @Size(max = 64)
    private String requestKey;
    @NotBlank(message = "知识库名称不能为空")
    @Size(max = 255)
    private String name;
    private String description;
    private String createdBy;
}
