package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.SessionContext;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Component;

@Component
public class IntentMemoryFilterStrategy {
    public MemoryFilterDecision decide(SessionContext ctx) {
        String signal = ((ctx != null && ctx.getUserIntent() != null ? ctx.getUserIntent().trim().toLowerCase() : "") + " "
                + (ctx != null && ctx.getCurrentTopic() != null ? ctx.getCurrentTopic().trim().toLowerCase() : ""));
        if (containsAny(signal, "药", "用药", "服药", "药物", "降压药", "胰岛素")) {
            return decision(List.of("MEDICATION", "ALLERGY", "SYMPTOM"), 0.8, true, 180, "medication");
        }
        if (containsAny(signal, "饮食", "晚饭", "早餐", "午饭", "加餐", "吃", "食谱", "控糖饮食")) {
            return decision(List.of("DIET", "ALLERGY", "PREFERENCE"), 0.7, false, 90, "diet");
        }
        if (containsAny(signal, "运动", "锻炼", "跑步", "健身", "训练")) {
            return decision(List.of("PREFERENCE", "SYMPTOM", "OTHER"), 0.7, false, 120, "exercise");
        }
        if (containsAny(signal, "症状", "疼", "不舒服", "血糖", "血压", "头晕", "失眠", "腹泻", "过敏")) {
            return decision(List.of("SYMPTOM", "ALLERGY", "MEDICATION"), 0.75, false, 45, "symptom");
        }
        return decision(List.of("SYMPTOM", "DIET", "PREFERENCE", "OTHER"), 0.7, false, 90, "default");
    }

    private static MemoryFilterDecision decision(List<String> types, double minConf, boolean verified, int days, String name) {
        return MemoryFilterDecision.builder().memoryTypes(new LinkedHashSet<>(types))
                .minConfidence(minConf).verifiedOnly(verified).recentDays(days).strategyName(name).build();
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String k : keywords) if (text.contains(k)) return true;
        return false;
    }

    @Value
    @Builder
    public static class MemoryFilterDecision {
        Set<String> memoryTypes;
        Double minConfidence;
        Boolean verifiedOnly;
        Integer recentDays;
        String strategyName;
    }
}
