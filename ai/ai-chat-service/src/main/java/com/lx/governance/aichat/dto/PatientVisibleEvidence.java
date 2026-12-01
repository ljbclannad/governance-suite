package com.lx.governance.aichat.dto;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 面向患者展示的轻量证据卡片。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PatientVisibleEvidence {
    private String citationId;
    private String docId;
    private String chunkId;
    private Long indexRevision;
    private String title;
    private String summary;
    private String source;
    private String trustLevel;
    private Map<String, Object> sourceMetadata;
}
