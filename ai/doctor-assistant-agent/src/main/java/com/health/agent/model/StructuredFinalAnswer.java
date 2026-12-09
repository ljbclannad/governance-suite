package com.health.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StructuredFinalAnswer {
    private String summary, riskLevel;
    private boolean needsAttention;
    private List<String> keyFindings, recommendedActions, uncertainties, supportingEvidence, evidenceSources, inferences;
    private List<StructuredEvidenceItem> evidenceDetails;

    public String toTextSummary() {
        return """
                问题摘要: %s
                关键发现: %s
                风险等级: %s
                建议动作: %s
                需要重点关注: %s
                不确定项: %s
                支撑证据: %s
                证据来源: %s
                归纳判断: %s
                """.formatted(
                summary == null ? "" : summary, join(keyFindings),
                riskLevel == null ? "UNKNOWN" : riskLevel, join(recommendedActions),
                needsAttention ? "是" : "否", join(uncertainties),
                join(supportingEvidence), join(evidenceSources), join(inferences)
        ).trim();
    }

    private static String join(List<String> items) {
        return items == null || items.isEmpty() ? "无" : String.join("；", items);
    }
}
