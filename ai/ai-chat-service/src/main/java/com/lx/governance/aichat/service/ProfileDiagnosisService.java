package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.DiagnosisResult;
import com.lx.governance.aichat.dto.RequiredField;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.rule.ProfileCompletionRule;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileDiagnosisService {
    private final ProfileCompletionRule completionRule;
    private final FollowUpStateManager followUpStateManager;

    public DiagnosisResult diagnoseProfile(UserProfileDTO profile, SessionContext sessionContext, String currentMessage) {
        long startTime = System.currentTimeMillis();
        try {
            String intent = sessionContext != null && sessionContext.getUserIntent() != null && !sessionContext.getUserIntent().isEmpty()
                    ? sessionContext.getUserIntent() : "健康咨询";
            List<RequiredField> requiredFields = completionRule.matchRequiredFields(intent, currentMessage);
            if (requiredFields.isEmpty()) {
                log.debug("未匹配到必需字段规则: intent={}", intent);
                return DiagnosisResult.builder().needsCompletion(false).missingFields(new ArrayList<>())
                        .reason("未匹配到必需字段规则").confidence(1.0).intent(intent).build();
            }
            String convId = sessionContext != null ? sessionContext.getConversationId() : null;
            List<DiagnosisResult.MissingField> missing = new ArrayList<>();
            for (RequiredField field : requiredFields) {
                if (convId != null && followUpStateManager.hasAskedField(convId, field.getPath())) {
                    log.debug("字段已追问过，跳过: {}", field.getPath());
                    continue;
                }
                if (completionRule.isFieldMissing(profile, field.getPath())) {
                    missing.add(DiagnosisResult.MissingField.builder().fieldPath(field.getPath())
                            .fieldName(field.getName()).priority(field.getPriority())
                            .suggestedQuestion(field.getQuestion()).build());
                }
            }
            missing.sort(Comparator.comparing(DiagnosisResult.MissingField::getPriority));
            boolean needsCompletion = missing.stream().anyMatch(f -> f.getPriority() == DiagnosisResult.FieldPriority.HIGH
                    || f.getPriority() == DiagnosisResult.FieldPriority.MEDIUM);
            log.info("画像诊断完成: intent={}, needsCompletion={}, missingFields={}, 耗时={}ms",
                    intent, needsCompletion, missing.size(), System.currentTimeMillis() - startTime);
            return DiagnosisResult.builder().needsCompletion(needsCompletion).missingFields(missing)
                    .reason(needsCompletion ? "关键画像字段缺失" : "画像完整")
                    .confidence(calculateConfidence(missing)).intent(intent).build();
        } catch (Exception e) {
            log.error("画像诊断失败", e);
            return DiagnosisResult.builder().needsCompletion(false).missingFields(new ArrayList<>())
                    .reason("诊断异常，降级处理").confidence(0.0).intent("未知").build();
        }
    }

    public List<String> generateFollowUpQuestions(DiagnosisResult diagnosis, int maxQuestions) {
        if (diagnosis == null || diagnosis.getMissingFields() == null) return new ArrayList<>();
        return diagnosis.getMissingFields().stream().limit(maxQuestions)
                .map(DiagnosisResult.MissingField::getSuggestedQuestion).filter(q -> q != null && !q.isEmpty()).toList();
    }

    private double calculateConfidence(List<DiagnosisResult.MissingField> missingFields) {
        if (missingFields.isEmpty()) return 1.0;
        int totalWeight = missingFields.stream().mapToInt(f -> switch (f.getPriority()) {
            case HIGH -> 3;
            case MEDIUM -> 2;
            case LOW -> 1;
        }).sum();
        return Math.max(0.0, Math.min(1.0, 1.0 - (Math.min(totalWeight, 15.0) / 15.0)));
    }
}
