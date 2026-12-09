package com.health.agent.service.agent;

import com.health.agent.dto.patient.PatientVisibleEvidence;
import com.health.agent.dto.patient.StructuredTaskResult;
import com.health.agent.dto.patient.TaskType;
import com.health.agent.model.StructuredEvidenceItem;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

@Component
public class PatientReplyComposer {
    public String composeCandidateReply(TaskType taskType, StructuredTaskResult result, boolean needsHumanReview) {
        String actionHint = firstAction(result);
        return switch (taskType) {
            case PATIENT_FOLLOW_UP_ANALYSIS -> {
                String reply = "我先帮你整理了这次随访里最需要关注的信息，建议继续补充近几天的关键数据和变化情况。";
                if (actionHint != null) reply += " 下一步可以先" + actionHint + "。";
                if (needsHumanReview) reply += " 这部分也会同步给医生进一步查看。";
                yield reply;
            }
            case RISK_STRATIFICATION_AND_ESCALATION -> {
                String summary = result != null ? result.getSummary() : null;
                yield (summary != null && (summary.contains("高风险") || summary.contains("立即")))
                        ? "结合你刚才提供的情况，建议尽快联系医生进一步评估；如果症状明显加重，请及时线下就医。"
                        : "结合目前提供的信息，建议先尽快联系医生进一步评估，在明确判断前先按保守方案观察。";
            }
            case NEXT_FOLLOW_UP_ACTION_RECOMMENDATION -> actionHint != null
                    ? "下一步建议先" + actionHint + "，再结合医生意见安排后续随访。"
                    : "下一步建议先补充最近几天的监测结果、症状变化和执行情况，再结合医生意见安排后续随访。";
            default -> Objects.requireNonNullElse(result != null ? result.getSummary() : null, "已收到你的情况，我们会继续谨慎评估。");
        };
    }

    public String composeAutoAnalysisFailureReply() {
        return "当前自动分析还没形成稳定结论，建议先补充近几天的症状、监测结果和执行情况，再由医生进一步评估。";
    }

    public List<PatientVisibleEvidence> buildPatientVisibleEvidence(StructuredTaskResult result) {
        if (result == null || result.getEvidenceDetails() == null) return List.of();
        return result.getEvidenceDetails().stream().filter(Objects::nonNull)
                .filter(i -> !Boolean.TRUE.equals(i.getUpstream()))
                .filter(i -> i.getTrustLevel() == null || !"LOW".equalsIgnoreCase(i.getTrustLevel()))
                .map(this::toVisible).filter(Objects::nonNull).limit(3).toList();
    }

    private String firstAction(StructuredTaskResult result) {
        List<String> actions = result != null ? result.getRecommendedActions() : null;
        return actions == null || actions.isEmpty() ? null : actions.get(0);
    }

    private PatientVisibleEvidence toVisible(StructuredEvidenceItem item) {
        String summary = nonBlank(item.getSnippet(), item.getSummary()), title = nonBlank(item.getTitle(), item.getSource());
        return summary == null && title == null ? null : PatientVisibleEvidence.builder()
                .title(title).summary(summary).source(item.getSource()).trustLevel(item.getTrustLevel()).build();
    }

    private String nonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) return primary;
        return fallback != null && !fallback.isBlank() ? fallback : null;
    }
}
