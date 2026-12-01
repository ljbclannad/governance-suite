package com.lx.governance.knowledgebase.ragflow;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class SyncJob {
    private Long id;
    private String kbId;
    private String docId;
    private Long revision;
    private String operation;
    private String phase;
    private String remoteId;
    private String status;
    private Integer attempts;
    private LocalDateTime nextRun;
    private LocalDateTime createdAt;
    private String errorCode;
}
