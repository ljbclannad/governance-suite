package com.lx.governance.knowledgebase.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识库响应
 */
@Data
public class KnowledgeBaseResponse {
    private String requestKey;
    private String datasetId;
    private String syncStatus;
    private String syncError;


    private String kbId;
    private String name;
    private String description;
    private String status;
    private Integer documentCount;
    private Integer chunkCount;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private String createdBy;
}
