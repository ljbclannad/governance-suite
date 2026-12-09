package com.health.agent.service.tool;

import com.health.agent.model.ChatMessage;
import com.health.agent.model.FollowUpTask;
import com.health.agent.model.WeightRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class AdherenceAnalysisService {
    @Value("${agent.adherence.analysis-window-days:14}")
    private int analysisWindowDays;
    @Value("${agent.adherence.min-weight-records:3}")
    private int minWeightRecords;

    public Map<String, Object> analyze(
            String customerId, List<WeightRecord> weightRecords, List<ChatMessage> chatMessages, List<FollowUpTask> followUpTasks) {
        List<String> evidence = new ArrayList<>(), gaps = new ArrayList<>();
        int dietScore = 1, exerciseScore = 1;
        long recentWeights = weightRecords.stream()
                .filter(r -> r.getRecordDate() != null && !r.getRecordDate().isBefore(LocalDate.now().minusDays(analysisWindowDays)))
                .count();
        if (recentWeights >= minWeightRecords) {
            dietScore++; exerciseScore++;
            evidence.add("近两周体重记录较完整");
        } else {
            gaps.add("近两周体重记录不足");
        }
        if (hasSignal(chatMessages, List.of("按饮食计划", "控制饮食", "少吃", "记录饮食", "晚餐控制"))) {
            dietScore++; evidence.add("聊天中出现正向饮食执行信号");
        }
        if (hasSignal(chatMessages, List.of("夜宵", "没控制", "暴食", "奶茶", "甜食"))) {
            dietScore--; evidence.add("聊天中出现饮食失控或未按计划执行信号");
        }
        if (hasSignal(chatMessages, List.of("快走", "跑步", "运动", "训练", "坚持住", "有氧"))) {
            exerciseScore++; evidence.add("聊天中出现正向运动执行信号");
        }
        if (hasSignal(chatMessages, List.of("没运动", "停了", "中断", "偷懒", "没怎么运动"))) {
            exerciseScore--; evidence.add("聊天中出现运动中断或缺失信号");
        }
        boolean overdue = followUpTasks.stream()
                .filter(t -> t.getStatus() == FollowUpTask.TaskStatusEnum.PENDING)
                .anyMatch(t -> t.getDueDate() != null && t.getDueDate().isBefore(LocalDate.now()));
        if (overdue) {
            dietScore--; exerciseScore--;
            gaps.add("存在逾期未完成的随访任务");
        }
        String diet = toLevel(dietScore), exercise = toLevel(exerciseScore);
        String overall = toLevel(Math.min(dietScore, exerciseScore));
        String riskLevel = "HIGH".equals(overall) ? "LOW" : "MEDIUM".equals(overall) ? "MEDIUM" : "HIGH";
        List<String> recommendations = new ArrayList<>();
        if ("LOW".equals(diet)) recommendations.add("优先复核近期饮食执行情况，明确夜宵、加餐和高糖摄入问题");
        if ("LOW".equals(exercise)) recommendations.add("复核近期运动执行频率，先恢复低门槛有氧活动");
        if (recommendations.isEmpty()) recommendations.add("继续保持当前减重执行计划，并维持规律记录");
        return Map.of(
                "customerId", customerId, "dietAdherence", diet, "exerciseAdherence", exercise,
                "overallAdherence", overall, "riskLevel", riskLevel, "evidence", evidence,
                "evidenceSources", List.of("WEIGHT_HISTORY", "CHAT_HISTORY", "FOLLOW_UP_TASK"),
                "gaps", gaps, "recommendations", recommendations);
    }

    private boolean hasSignal(List<ChatMessage> messages, List<String> keywords) {
        return messages.stream()
                .filter(m -> "USER".equalsIgnoreCase(m.getSender()))
                .map(ChatMessage::getMessage)
                .filter(t -> t != null && !t.isBlank())
                .map(t -> t.toLowerCase(Locale.ROOT))
                .anyMatch(t -> keywords.stream().anyMatch(k -> t.contains(k.toLowerCase(Locale.ROOT))));
    }

    private String toLevel(int score) { return score >= 2 ? "HIGH" : score == 1 ? "MEDIUM" : "LOW"; }
}
