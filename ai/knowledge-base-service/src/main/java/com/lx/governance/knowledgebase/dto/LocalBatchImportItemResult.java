package com.lx.governance.knowledgebase.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class LocalBatchImportItemResult {

    /** manifest 中从 1 开始的条目序号。 */
    private Integer itemIndex;

    private String sourcePath;

    private String sourceMetadata;

    private String errorCode;

    private String title;

    private String fileType;

    private String status;

    private String docId;

    private String tags;

    private String businessDomain;

    private String applicableScope;

    private String trustLevel;

    private String errorMessage;
}
