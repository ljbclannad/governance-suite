package com.lx.governance.knowledgebase.dto;

import lombok.Data;

@Data
public class DocumentGovernanceUpdateRequest {
    /** 操作者实际查看的文档修订，禁止把旧修订的审核应用到新修订。 */
    private Long expectedRevision;
    private String reviewStatus;
    private String reviewer;
    private String reviewComment;
    private String version;
    private String publishDate;
    private String expiresAt;
    private String replacementVersion;
    private String invalidReason;
}
