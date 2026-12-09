package com.health.agent.service.tool;

import com.health.agent.config.DoctorSafetyProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

@Service
public class WeightPlateauService {
    private int windowDays = 14;
    private double maxWeightChangeKg = 0.5d;
    private int recentTrendDays = 7;
    private double recentDownwardThresholdKg = 0.2d;

    public WeightPlateauService() {}

    public WeightPlateauService(DoctorSafetyProperties properties) {
        applyProperties(properties);
    }

    @Autowired(required = false)
    void applyProperties(DoctorSafetyProperties properties) {
        if (properties == null || properties.getWeightPlateau() == null) return;
        DoctorSafetyProperties.WeightPlateau wp = properties.getWeightPlateau();
        this.windowDays = wp.getWindowDays();
        this.maxWeightChangeKg = wp.getMaxWeightChangeKg();
        this.recentTrendDays = wp.getRecentTrendDays();
        this.recentDownwardThresholdKg = wp.getRecentDownwardThresholdKg();
    }

    public Map<String, Object> detectPlateau(List<Map<String, Object>> weightRecords) {
        LocalDate today = LocalDate.now(), windowStart = today.minusDays(windowDays - 1L);
        List<RecordPoint> points = normalize(weightRecords);
        points.removeIf(p -> p.date().isBefore(windowStart) || p.date().isAfter(today));
        if (points.size() < 2) return insufficientData();
        points.sort(Comparator.comparing(RecordPoint::date));
        double totalChange = points.get(points.size() - 1).weight() - points.get(0).weight();
        LocalDate recentStart = today.minusDays(recentTrendDays - 1L);
        List<RecordPoint> recent = points.stream().filter(p -> !p.date().isBefore(recentStart)).toList();
        if (recent.size() < 2) return insufficientData();
        double recentChange = recent.get(recent.size() - 1).weight() - recent.get(0).weight();
        String recentTrend = recentChange < -recentDownwardThresholdKg ? "DOWNWARD"
                : recentChange > recentDownwardThresholdKg ? "UPWARD" : "PLATEAU";
        boolean plateau = Math.abs(totalChange) < maxWeightChangeKg && !"DOWNWARD".equals(recentTrend);
        return Map.of(
                "isPlateau", plateau, "windowDays", windowDays, "weightChangeKg", round(totalChange),
                "recentTrend", recentTrend, "recentChangeKg", round(recentChange),
                "reasonCode", plateau ? "PLATEAU" : "NO_PLATEAU",
                "reason", (plateau
                        ? "近%d天窗口内体重变化较小，且最近%d天未出现明显下降趋势，可判定为减重停滞期。".formatted(windowDays, recentTrendDays)
                        : "最近%d天仍存在下降趋势或近%d天窗口内体重变化达到停滞阈值，暂不判定为停滞期。".formatted(recentTrendDays, windowDays)),
                "evidence", List.of("近%d天体重变化 %.1fkg".formatted(windowDays, round(totalChange)),
                        "最近%d天趋势为 %s".formatted(recentTrendDays, recentTrend)),
                "evidenceSources", List.of("WEIGHT_HISTORY"));
    }

    private Map<String, Object> insufficientData() {
        return Map.of("isPlateau", false, "windowDays", windowDays, "weightChangeKg", 0.0,
                "recentTrend", "UNKNOWN", "recentChangeKg", 0.0, "reasonCode", "INSUFFICIENT_DATA",
                "reason", "近%d天窗口或其中最近%d天的有效体重记录不足两条，无法判断是否进入停滞期。".formatted(windowDays, recentTrendDays));
    }

    private List<RecordPoint> normalize(List<Map<String, Object>> weightRecords) {
        List<RecordPoint> points = new ArrayList<>();
        if (weightRecords == null) return points;
        for (Map<String, Object> r : weightRecords) {
            Object d = r.get("date"), w = r.get("weight");
            if (d != null && w != null) points.add(new RecordPoint(LocalDate.parse(String.valueOf(d)), ((Number) w).doubleValue()));
        }
        return points;
    }

    private double round(double v) { return Math.round(v * 10) / 10.0; }

    private record RecordPoint(LocalDate date, double weight) {}
}
