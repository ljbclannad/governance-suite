package com.lx.governance.knowledgebase.dto;

import lombok.Data;
import java.util.Map;
import org.springframework.beans.BeanUtils;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import com.lx.governance.knowledgebase.ragflow.SourceMetadata;

import java.time.LocalDateTime;

/**
 * 文档信息响应
 */
@Data
public class DocumentInfoResponse {
    private Long revision;
    private Long indexRevision;
    private String reviewStatus;
    private Boolean invalidated;

    private String docId;
    private String kbId;
    private String title;

    /** 经过字段校验的来源元数据 JSON；审核状态由治理接口维护。 */
    private String sourceMetadata;

    /** 当前治理视图，与检索引用使用同一解析入口；来源快照保持不变。 */
    private Map<String, Object> currentSourceMetadata;

    public static DocumentInfoResponse from(KnowledgeDocument document) {
        DocumentInfoResponse response = new DocumentInfoResponse();
        BeanUtils.copyProperties(document, response);
        response.setCurrentSourceMetadata(SourceMetadata.current(document).evidence());
        return response;
    }
    private String tags;
    private String businessDomain;
    private String source;
    private String applicableScope;
    private String trustLevel;
    private String fileName;
    private String fileType;
    private Long fileSize;
    private String contentHash;
    private String status;
    private Boolean isActive;
    private Boolean isArchived;
    private Integer chunkCount;
    private String processingStage;
    private Integer processingProgress;
    private Integer retryCount;
    private LocalDateTime lastRetryTime;
    private String lastErrorStage;
    private String createdBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private LocalDateTime processStartTime;
    private LocalDateTime processEndTime;
    private String errorMessage;
    private LocalDateTime uploadTime;
}
