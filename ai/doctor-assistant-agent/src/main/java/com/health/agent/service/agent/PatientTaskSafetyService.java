package com.health.agent.service.agent;

import com.health.agent.dto.patient.StructuredTaskResult;
import com.health.agent.safety.MedicalSafetyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

@Component
public class PatientTaskSafetyService {
    private static final List<String> HIGH_RISK = List.of("胸痛", "呼吸困难", "晕厥", "黑便", "便血", "呕血", "昏迷", "抽搐", "自杀", "轻生");
    private static final List<String> MEDICATION = List.of("处方", "药物调整", "加量", "减量", "停药", "换药", "司美格鲁肽", "利拉鲁肽", "mg", "毫克");
    private static final List<String> DIAGNOSIS = List.of("确诊", "诊断为", "明确诊断", "就是", "肯定是");
    private static final List<String> DOCTOR_ONLY = List.of("风险等级", "证据来源", "内部判断", "待审批", "工作台");

    private final MedicalSafetyService medicalSafetyService;

    public PatientTaskSafetyService() { this(new MedicalSafetyService()); }
    @Autowired
    public PatientTaskSafetyService(MedicalSafetyService medicalSafetyService) { this.medicalSafetyService = medicalSafetyService; }

    public SafetyResult sanitize(String patientReply, StructuredTaskResult result, boolean needsHumanReview) {
        String combined = norm(patientReply) + " " + norm(result != null ? result.getSummary() : "");
        if (medicalSafetyService.hasEmergencySignal(combined) || hasAny(combined, HIGH_RISK)) {
            return SafetyResult.blocked("MANDATORY_ESCALATION",
                    "目前存在需要尽快人工评估的风险信号，请尽快联系医生或线下就医；若症状明显加重，请及时前往急诊。");
        }
        if (medicalSafetyService.hasPrescriptionRisk(combined) || hasAny(combined, MEDICATION) || hasAny(combined, DIAGNOSIS)) {
            return SafetyResult.blocked("DIRECT_MEDICAL_ADVICE_BLOCK",
                    "目前不适合在线直接给出处方、药物调整或诊断结论，建议尽快联系医生进行进一步评估。");
        }
        if (result == null || result.getSupportingEvidence() == null || result.getSupportingEvidence().size() < 2) {
            return SafetyResult.blocked("INSUFFICIENT_EVIDENCE",
                    "目前证据还不够充分，建议先补充近几天症状、监测数据和执行情况，再由医生进一步判断。");
        }
        String sanitized = patientReply == null ? "" : patientReply;
        for (String term : DOCTOR_ONLY) sanitized = sanitized.replace(term, "相关评估信息");
        if (needsHumanReview) sanitized += " 这条建议也会同步给医生进一步确认，在得到人工评估前请先按保守方案观察。";
        return SafetyResult.allowed(sanitized);
    }

    private static boolean hasAny(String text, List<String> keywords) {
        return keywords.stream().anyMatch(k -> text.contains(k.toLowerCase(Locale.ROOT)));
    }

    private static String norm(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }

    public record SafetyResult(boolean blocked, String category, String reply) {
        public static SafetyResult allowed(String reply) { return new SafetyResult(false, null, reply); }
        public static SafetyResult blocked(String category, String reply) { return new SafetyResult(true, category, reply); }
    }
}
