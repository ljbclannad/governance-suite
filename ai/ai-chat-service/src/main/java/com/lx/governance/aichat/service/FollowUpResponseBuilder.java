package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.DiagnosisResult;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class FollowUpResponseBuilder {
    private static final List<Map.Entry<String, String>> GREETINGS = List.of(
            Map.entry("血糖", "我很乐意帮您管理血糖健康！"),
            Map.entry("饮食", "我会为您提供个性化的饮食建议！"),
            Map.entry("运动", "让我为您制定合适的运动计划！"),
            Map.entry("血压", "我会帮您更好地管理血压！"),
            Map.entry("减肥", "我会为您制定科学的减重方案！"),
            Map.entry("用药", "我会为您提供安全的用药建议！"),
            Map.entry("睡眠", "我会帮您改善睡眠质量！"));

    public String buildFollowUpMessage(List<String> questions, DiagnosisResult diagnosis) {
        if (questions == null || questions.isEmpty()) return "为了给您更准确的建议，我需要了解更多信息。";
        StringBuilder message = new StringBuilder(greeting(diagnosis)).append("\n\n");
        if (questions.size() == 1) return message.append(questions.get(0)).toString();
        message.append("为了给您更准确的建议，我需要了解以下信息：\n");
        for (int i = 0; i < questions.size(); i++) message.append(i + 1).append(". ").append(questions.get(i)).append("\n");
        return message.append("\n您可以一次回答所有问题，也可以逐个回答。").toString();
    }

    private String greeting(DiagnosisResult diagnosis) {
        String intent = diagnosis != null ? diagnosis.getIntent() : null;
        if (intent != null) {
            for (var e : GREETINGS) if (intent.contains(e.getKey())) return e.getValue();
        }
        return "我会尽力为您提供专业的健康建议！";
    }
}
