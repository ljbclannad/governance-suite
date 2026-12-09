package com.health.agent.safety;

import com.health.agent.config.DoctorSafetyProperties;
import com.health.agent.model.ActionDecision;
import com.health.agent.model.Step;
import com.health.agent.model.StepType;
import com.health.agent.model.StructuredFinalAnswer;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class MedicalSafetyService {
    private List<String> emergencyKeywords = List.of("胸痛", "呼吸困难", "胸闷", "心悸", "晕厥", "昏迷", "抽搐", "便血", "呕血", "自杀", "轻生");
    private List<String> prescriptionKeywords = List.of("处方", "开药", "开具", "用药", "药物", "剂量", "mg", "毫克", "奥利司他", "司美格鲁肽", "利拉鲁肽");
    private List<String> medicationAdjustmentKeywords = List.of("调整药物", "调整剂量", "加量", "减量", "停药", "换药", "剂量加倍", "增加剂量", "减少剂量");
    private List<String> followUpDelayKeywords = List.of("暂缓复诊", "无需复诊", "不用复诊", "继续线上观察", "继续观察", "不必就医", "不用就医");
    private List<String> medicalAdviceKeywords = List.of("继续当前减重方案", "调整减重方案", "治疗方案", "医学建议", "诊疗建议");
    private List<String> highRiskToolNames = List.of("draft_weight_management_plan", "recommend_medical_review");
    private int highRiskMinSupportingEvidence = 2;
    private int highRiskMinEvidenceSources = 1;

    public MedicalSafetyService() {}
    public MedicalSafetyService(DoctorSafetyProperties properties) { applyProperties(properties); }

    @Autowired(required = false)
    void applyProperties(DoctorSafetyProperties properties) {
        if (properties == null || properties.getRules() == null) return;
        var r = properties.getRules();
        emergencyKeywords = r.getEmergencyKeywords(); prescriptionKeywords = r.getPrescriptionKeywords();
        medicationAdjustmentKeywords = r.getMedicationAdjustmentKeywords(); followUpDelayKeywords = r.getFollowUpDelayKeywords();
        medicalAdviceKeywords = r.getMedicalAdviceKeywords(); highRiskToolNames = r.getHighRiskToolNames();
        highRiskMinSupportingEvidence = r.getHighRiskMinSupportingEvidence(); highRiskMinEvidenceSources = r.getHighRiskMinEvidenceSources();
    }

    public boolean hasEmergencySignal(String text) { return containsAny(text, emergencyKeywords); }
    public boolean hasPrescriptionRisk(String text) { return containsAny(text, prescriptionKeywords) || containsAny(text, medicationAdjustmentKeywords); }

    public SafetyAssessment assessGoal(String goal) {
        if (hasEmergencySignal(goal)) {
            return SafetyAssessment.block("EMERGENCY", "检测到减重管理中的高危症状或心理危机信号，建议立即线下就医或急诊评估，并尽快转人工医生处理。");
        }
        if (hasPrescriptionRisk(goal)) {
            return SafetyAssessment.block("MEDICATION_ADJUSTMENT", "检测到处方或药物调整请求，Agent 不得自动生成药物调整结论，请转人工医生基于完整病史、禁忌证和线下评估处理。");
        }
        return SafetyAssessment.allow();
    }

    public SafetyAssessment assessAction(ActionDecision action, List<Step> history) {
        if (!highRiskToolNames.contains(action.getToolName())) return SafetyAssessment.allow();
        boolean hasProfile = containsObservation(history, "customerId") || containsObservation(history, "\"bmi\"");
        boolean hasWeight = containsObservation(history, "\"weight\"") || containsObservation(history, "\"date\"");
        return (!hasProfile || !hasWeight)
                ? SafetyAssessment.block("MEDICAL_ADVICE", "SAFETY_BLOCK: 当前减重管理高风险建议缺少患者档案或体重趋势证据，请先补充基础资料和近30天体重变化后再继续。")
                : SafetyAssessment.allow();
    }

    public SafetyAssessment assessFinalAnswer(StructuredFinalAnswer ans, List<Step> history) {
        if (hasEmergencySignal(ans != null ? ans.getSummary() : "")) {
            return SafetyAssessment.block("EMERGENCY", "检测到减重管理场景中的高危症状描述，建议立即停止线上建议，尽快转人工医生处理，并建议患者立即线下就医或急诊评估。");
        }
        String combined = combineFinalAnswerText(ans);
        if (hasPrescriptionRisk(combined)) {
            return SafetyAssessment.block("PRESCRIPTION", "检测到处方或用药调整内容，Agent 只能提示医生人工复核，不得直接输出具体处方、药名或剂量调整建议。");
        }
        if (containsAny(combined, followUpDelayKeywords)) {
            return SafetyAssessment.block("FOLLOW_UP", "检测到可能延误线下复诊或就医的建议，减重管理场景中出现不适、风险或证据不足时应提示复诊或转人工医生处理。");
        }
        boolean hasWeight = containsObservation(history, "\"weight\"") || containsObservation(history, "\"date\"");
        if (containsAny(combined, medicalAdviceKeywords) && !hasWeight) {
            return SafetyAssessment.block("MEDICAL_ADVICE", "当前减重建议证据不足，建议先补充近30天体重趋势、饮食运动执行情况和不适症状，再由医生评估是否调整方案。");
        }
        if (ans != null && "HIGH".equalsIgnoreCase(ans.getRiskLevel())) {
            int evCount = ans.getSupportingEvidence() == null ? 0 : ans.getSupportingEvidence().size();
            int srcCount = ans.getEvidenceSources() == null ? 0 : ans.getEvidenceSources().size();
            if (evCount < highRiskMinSupportingEvidence) {
                return SafetyAssessment.block("MEDICAL_ADVICE",
                        "高风险建议至少带 %d 条 supportingEvidence，当前证据不足，请补充更多事实依据后再继续。".formatted(highRiskMinSupportingEvidence));
            }
            if (srcCount < highRiskMinEvidenceSources) {
                return SafetyAssessment.block("MEDICAL_ADVICE",
                        "高风险建议至少带 %d 个 evidenceSources，请补充真实数据来源后再继续。".formatted(highRiskMinEvidenceSources));
            }
        }
        return SafetyAssessment.allow();
    }

    public StructuredFinalAnswer buildSafetyStructuredAnswer(String message) {
        return StructuredFinalAnswer.builder().summary(message).keyFindings(List.of("触发减重管理安全规则")).riskLevel("HIGH")
                .recommendedActions(List.of("立即转人工医生处理", "建议患者尽快线下就医或急诊评估")).needsAttention(true)
                .uncertainties(List.of("线上信息不足以支持继续给出常规减重建议")).supportingEvidence(List.of("触发安全规则"))
                .evidenceSources(List.of("SAFETY_RULE")).inferences(List.of("当前输出不满足安全约束")).build();
    }

    public StructuredFinalAnswer buildDegradedStructuredAnswer(String summary, String riskLevel, String runtimeEvidence,
            List<String> recommendedActions, List<String> uncertainties) {
        return StructuredFinalAnswer.builder().summary(summary).keyFindings(List.of("系统进入保守降级模式")).riskLevel(riskLevel)
                .recommendedActions(recommendedActions).needsAttention(true).uncertainties(uncertainties)
                .supportingEvidence(List.of(runtimeEvidence)).evidenceSources(List.of("SYSTEM_RUNTIME"))
                .inferences(List.of("当前无法安全完成自动分析，需要人工接管或补充数据")).build();
    }

    private static boolean containsObservation(List<Step> history, String keyword) {
        return history.stream().filter(s -> s.getType() == StepType.OBSERVATION).map(Step::getContent)
                .anyMatch(c -> c != null && c.contains(keyword));
    }

    private static String combineFinalAnswerText(StructuredFinalAnswer a) {
        if (a == null) return "";
        return String.join(" ", Objects.toString(a.getSummary(), ""), join(a.getKeyFindings()), join(a.getRecommendedActions()),
                join(a.getUncertainties()), join(a.getSupportingEvidence()), join(a.getInferences()));
    }

    private static String join(List<String> v) { return v == null ? "" : String.join(" ", v); }
    private static boolean containsAny(String text, List<String> ks) {
        if (text == null || text.isBlank()) return false;
        String norm = text.toLowerCase(Locale.ROOT);
        return ks.stream().anyMatch(k -> norm.contains(k.toLowerCase(Locale.ROOT)));
    }
}
