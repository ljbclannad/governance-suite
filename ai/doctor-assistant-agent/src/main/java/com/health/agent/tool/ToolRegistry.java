package com.health.agent.tool;

import com.alibaba.fastjson2.JSON;
import com.health.agent.engine.AgentToolCatalog;
import com.health.agent.model.*;
import com.health.agent.scene.doctor.tool.DoctorToolDefinitionRegistry;
import com.health.agent.service.tool.*;
import com.lx.governance.agentplatform.model.AgentAccessContext;
import com.lx.governance.agentplatform.model.ToolDefinition;
import com.lx.governance.agentplatform.model.ToolDescriptor;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Component
public class ToolRegistry implements AgentToolCatalog {
    private static final List<String> SYMPTOM_KEYWORDS = List.of(
            "胸痛", "呼吸困难", "头晕", "恶心", "呕吐", "腹泻", "失眠", "焦虑", "抑郁", "食欲差");
    private static final Map<String, String> SLOT_MAP = Map.ofEntries(
            Map.entry("get_patient_profile", "patient_profile"),
            Map.entry("get_weight_history", "weight_history"),
            Map.entry("get_chat_history", "chat_history"),
            Map.entry("get_prescription_history", "prescription_history"),
            Map.entry("get_follow_up_tasks", "follow_up_tasks"),
            Map.entry("create_follow_up_task", "follow_up_tasks"),
            Map.entry("analyze_weight_trend", "weight_trend_analysis"),
            Map.entry("detect_weight_plateau", "plateau_assessment"),
            Map.entry("analyze_adherence_signals", "adherence_analysis"),
            Map.entry("get_health_knowledge", "health_knowledge"),
            Map.entry("triage_red_flags", "red_flag_triage"),
            Map.entry("analyze_medication_adherence", "medication_adherence_analysis"),
            Map.entry("summarize_symptom_timeline", "symptom_timeline"),
            Map.entry("assess_follow_up_urgency", "follow_up_urgency_assessment"),
            Map.entry("generate_patient_education_points", "patient_education_points"),
            Map.entry("check_self_monitoring_completeness", "self_monitoring_completeness"),
            Map.entry("extract_structured_symptoms", "structured_symptoms"),
            Map.entry("screen_mental_health_risk", "mental_health_risk_screen"),
            Map.entry("recommend_follow_up_data_requests", "follow_up_data_requests"));

    private final Map<String, Tool> tools = new HashMap<>();
    private final DoctorToolDefinitionRegistry doctorToolDefinitionRegistry;

    public ToolRegistry(DoctorToolDefinitionRegistry doctorToolDefinitionRegistry) {
        this.doctorToolDefinitionRegistry = doctorToolDefinitionRegistry;
    }

    @Autowired private PatientService patientService;
    @Autowired private FollowUpTaskService followUpTaskService;
    @Autowired private HealthKnowledgeService healthKnowledgeService;
    @Autowired private WeightPlateauService weightPlateauService;
    @Autowired private AdherenceAnalysisService adherenceAnalysisService;

    public static String resolveContextSlot(String toolName) {
        return SLOT_MAP.getOrDefault(toolName, toolName);
    }

    @PostConstruct
    public void registerTools() {
        log.info("开始注册工具...");
        tools.clear();
        doctorToolDefinitionRegistry.listDefinitions().forEach(def -> {
            ToolRiskLevel risk = ToolRiskLevel.LOW;
            if (def.getRiskLevel() != null && !def.getRiskLevel().isBlank()) {
                try { risk = ToolRiskLevel.valueOf(def.getRiskLevel()); } catch (IllegalArgumentException ignored) {}
            }
            Tool tool = Tool.builder().name(def.getToolName()).description(def.getDescription())
                    .riskLevel(risk).inputSchema(def.getSchema()).executor(resolveExecutor(def.getToolName())).build();
            tools.put(tool.getName(), tool);
            log.debug("注册工具: {} ({})", tool.getName(), tool.getRiskLevel());
        });
        log.info("工具注册完成，共注册 {} 个工具", tools.size());
    }

    public Tool getTool(String name) { return tools.get(name); }
    public ToolDefinition getDefinition(String name) { return doctorToolDefinitionRegistry.findDefinition(name).orElse(null); }
    public List<Tool> getAllTools() { return new ArrayList<>(tools.values()); }

    @Override
    public List<ToolDescriptor> listToolDescriptors(AgentAccessContext accessContext) {
        return doctorToolDefinitionRegistry.listToolDescriptors().stream()
                .filter(d -> tools.containsKey(d.getToolName()))
                .filter(d -> ToolAccessPolicy.allows(getDefinition(d.getToolName()), accessContext)).toList();
    }

    private ToolExecutor resolveExecutor(String toolName) {
        return switch (toolName) {
            case "get_patient_profile" -> this::getPatientProfile;
            case "get_weight_history" -> this::getWeightHistory;
            case "get_chat_history" -> this::getChatHistory;
            case "get_prescription_history" -> this::getPrescriptionHistory;
            case "calculate_bmi" -> this::calculateBmi;
            case "analyze_weight_trend" -> this::analyzeWeightTrend;
            case "detect_weight_plateau" -> in -> {
                @SuppressWarnings("unchecked") List<Map<String, Object>> r = (List<Map<String, Object>>) in.get("weightRecords");
                return toolOutput("plateau_assessment", weightPlateauService.detectPlateau(r), "已完成平台期判断", "WEIGHT_HISTORY");
            };
            case "analyze_adherence_signals" -> in -> {
                String cid = str(in, "customerId");
                Map<String, Object> d = adherenceAnalysisService.analyze(cid,
                        patientService.getWeightHistory(cid, intArg(in, "recentDays", 14)),
                        patientService.getChatHistory(cid, 20),
                        followUpTaskService.getTasksByCustomerId(cid, intArg(in, "taskLimit", 10)));
                return toolOutput("adherence_analysis", d, "已完成依从性分析", "CHAT_HISTORY");
            };
            case "get_health_knowledge" -> in -> buildKnowledgeOutput("health_knowledge", str(in, "topic"),
                    healthKnowledgeService.getByTopic(str(in, "topic"), 3), "相关健康知识");
            case "search_medical_knowledge" -> in -> buildKnowledgeOutput("medical_knowledge", str(in, "query"),
                    healthKnowledgeService.searchMedicalKnowledge(str(in, "query"), 5), "医疗知识");
            case "search_medication_guidance" -> in -> buildKnowledgeOutput("medication_guidance", str(in, "query"),
                    healthKnowledgeService.searchMedicationGuidance(str(in, "query"), 5), "用药指导");
            case "search_follow_up_protocol" -> in -> buildKnowledgeOutput("follow_up_protocol", str(in, "query"),
                    healthKnowledgeService.searchFollowUpProtocol(str(in, "query"), 5), "随访规范");
            case "search_red_flag_guideline" -> in -> buildKnowledgeOutput("red_flag_guideline", str(in, "query"),
                    healthKnowledgeService.searchRedFlagGuideline(str(in, "query"), 5), "红旗症状指引");
            case "triage_red_flags" -> this::triageRedFlags;
            case "analyze_medication_adherence" -> this::analyzeMedicationAdherence;
            case "summarize_symptom_timeline" -> in -> {
                List<ChatMessage> msgs = patientService.getChatHistory(str(in, "customerId"), intArg(in, "limit", 20));
                List<Map<String, Object>> sym = detectSymptoms(msgs);
                String latest = msgs.stream().map(ChatMessage::getCreatedAt).filter(Objects::nonNull)
                        .max(LocalDateTime::compareTo).map(t -> t.toLocalDate().toString()).orElse("");
                return toolOutput("symptom_timeline", map("summary", sym.isEmpty() ? "近期聊天中未抽取到明确症状时间线" : "已抽取到近期症状时间线",
                        "timeline", sym, "latestSymptomDate", latest, "evidenceSources", List.of("CHAT_HISTORY")), "已完成症状时间线总结", "CHAT_HISTORY");
            };
            case "assess_follow_up_urgency" -> this::assessFollowUpUrgency;
            case "generate_patient_education_points" -> this::generatePatientEducationPoints;
            case "check_self_monitoring_completeness" -> this::checkSelfMonitoringCompleteness;
            case "extract_structured_symptoms" -> in -> {
                List<Map<String, Object>> sym = detectSymptoms(patientService.getChatHistory(str(in, "customerId"), intArg(in, "limit", 20)));
                return toolOutput("structured_symptoms", map("symptoms", sym, "symptomCount", sym.size(),
                        "evidenceSources", List.of("CHAT_HISTORY")), "已完成症状结构化抽取", "CHAT_HISTORY");
            };
            case "screen_mental_health_risk" -> this::screenMentalHealthRisk;
            case "recommend_follow_up_data_requests" -> this::recommendFollowUpDataRequests;
            case "send_reminder" -> in -> {
                String cid = str(in, "customerId"), msg = str(in, "message");
                log.info("发送提醒: customerId={}, message={}", cid, msg);
                return toolOutput("reminder_result", Map.of("success", true, "message", "提醒已发送"),
                        "已发送提醒消息", "FOLLOW_UP_TASK", Map.of("customerId", cid, "message", msg));
            };
            case "create_follow_up_task" -> this::createFollowUpTask;
            case "send_health_report" -> in -> {
                String cid = str(in, "customerId");
                log.info("发送健康报告: customerId={}", cid);
                return toolOutput("health_report_result", Map.of("success", true, "message", "报告已发送"),
                        "已发送健康报告", "FOLLOW_UP_TASK", Map.of("customerId", cid));
            };
            case "draft_weight_management_plan" -> in -> blockedHighRisk("draftWeightManagementPlan");
            case "recommend_medical_review" -> in -> blockedHighRisk("recommendMedicalReview");
            default -> throw new IllegalStateException("未配置工具执行器: " + toolName);
        };
    }

    private Object getPatientProfile(Map<String, Object> input) {
        String cid = str(input, "customerId");
        log.info("查询患者档案: {}", cid);
        PatientProfile p = patientService.getProfile(cid);
        if (p == null) {
            return toolOutput("patient_profile", Map.of("error", "患者档案不存在"),
                    "未找到患者档案", "PATIENT_PROFILE", Map.of("customerId", cid));
        }
        return toolOutput("patient_profile", Map.of(
                "customerId", p.getCustomerId(), "name", p.getName(), "age", p.getAge(), "gender", p.getGender(),
                "height", p.getHeight(), "currentWeight", p.getCurrentWeight(), "targetWeight", p.getTargetWeight(),
                "chronicDiseases", parseList(p.getChronicDiseases()), "bmi", p.getBmi()), "已获取患者基础档案", "PATIENT_PROFILE");
    }

    private List<String> parseList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try { return JSON.parseArray(json, String.class); } catch (Exception e) { return Arrays.asList(json.split(",")); }
    }

    private Object getWeightHistory(Map<String, Object> input) {
        String cid = str(input, "customerId"); int days = intArg(input, "days", 30);
        log.info("查询体重历史: customerId={}, days={}", cid, days);
        List<Map<String, Object>> data = patientService.getWeightHistory(cid, days).stream()
                .map(r -> map("date", r.getRecordDate().toString(), "weight", r.getWeight(),
                        "bmi", r.getBmi() != null ? r.getBmi() : 0.0)).toList();
        return toolOutput("weight_history", data, "已获取近%d天体重记录".formatted(days), "WEIGHT_HISTORY");
    }

    private Object getChatHistory(Map<String, Object> input) {
        String cid = str(input, "customerId"); int limit = intArg(input, "limit", 20);
        log.info("查询聊天记录: customerId={}, limit={}", cid, limit);
        List<Map<String, Object>> data = patientService.getChatHistory(cid, limit).stream()
                .map(m -> map("date", m.getCreatedAt().toLocalDate().toString(),
                        "message", m.getMessage(), "sender", m.getSender())).toList();
        return toolOutput("chat_history", data, "已获取最近%d条聊天记录".formatted(limit), "CHAT_HISTORY");
    }

    private Object getPrescriptionHistory(Map<String, Object> input) {
        String cid = str(input, "customerId"); int limit = intArg(input, "limit", 10);
        log.info("查询处方历史: customerId={}, limit={}", cid, limit);
        List<Map<String, Object>> data = patientService.getPrescriptionHistory(cid, limit).stream()
                .map(p -> map("date", p.getCreatedAt().toLocalDate().toString(), "medication", p.getMedication(),
                        "dosage", orEmpty(p.getDosage()), "duration", orEmpty(p.getDuration()))).toList();
        return toolOutput("prescription_history", data, "已获取最近%d条处方记录".formatted(limit), "PRESCRIPTION_HISTORY");
    }

    private Object calculateBmi(Map<String, Object> input) {
        double w = ((Number) input.get("weight")).doubleValue(), h = ((Number) input.get("height")).doubleValue();
        double bmi = w / Math.pow(h / 100.0, 2);
        String cat = bmi < 18.5 ? "偏瘦" : bmi < 24 ? "正常" : bmi < 28 ? "超重" : "肥胖";
        return toolOutput("bmi_assessment", Map.of("bmi", Math.round(bmi * 10.0) / 10.0, "category", cat), "已完成BMI计算", "CALCULATION");
    }

    @SuppressWarnings("unchecked")
    private Object analyzeWeightTrend(Map<String, Object> input) {
        List<Map<String, Object>> records = (List<Map<String, Object>>) input.get("weightRecords");
        if (records.isEmpty()) return toolOutput("weight_trend_analysis", Map.of("trend", "无数据"), "体重记录为空，无法分析趋势", "WEIGHT_HISTORY");
        double first = ((Number) records.get(0).get("weight")).doubleValue();
        double last = ((Number) records.get(records.size() - 1).get("weight")).doubleValue();
        double change = last - first;
        String trend = Math.abs(change) < 0.5 ? "稳定" : change > 0 ? "上升" : "下降";
        return toolOutput("weight_trend_analysis", Map.of(
                "trend", trend, "change", Math.round(change * 10) / 10.0, "totalRecords", records.size(),
                "evidence", List.of("起始体重 %.1fkg，当前体重 %.1fkg".formatted(first, last), "共分析 %d 条体重记录".formatted(records.size())),
                "evidenceSources", List.of("WEIGHT_HISTORY")), "已完成体重趋势分析", "WEIGHT_HISTORY");
    }

    private Object buildKnowledgeOutput(String slot, String query, List<HealthKnowledge> list, String type) {
        if (list == null || list.isEmpty()) {
            Map<String, Object> data = Map.of("query", query, "found", false, "message", "未找到相关" + type + "，建议结合患者情况进一步确认");
            return ToolExecutionOutput.builder().data(data).summary("未找到相关" + type).stateUpdates(Map.of(slot, data)).build();
        }
        List<Map<String, Object>> data = list.stream().map(k -> {
            Map<String, Object> row = knowledgeMetaRow(k);
            row.put("category", k.getCategory());
            row.put("content", k.getContent());
            row.put("applicableScope", orEmpty(k.getApplicableScope()));
            return row;
        }).toList();
        return toolOutput(slot, data, "已检索到相关" + type, "HEALTH_KNOWLEDGE");
    }

    private Map<String, Object> knowledgeMetaRow(HealthKnowledge k) {
        return map("title", k.getTitle(), "source", orEmpty(k.getSource()), "trustLevel", orEmpty(k.getTrustLevel()),
                "metadata", k.getMetadata() != null ? k.getMetadata() : Map.of(),
                "hitReason", orEmpty(k.getHitReason()), "score", k.getScore());
    }

    private Object createFollowUpTask(Map<String, Object> input) {
        String cid = str(input, "customerId"), desc = str(input, "taskDescription"), dueDate = str(input, "dueDate");
        log.info("创建随访任务: customerId={}, task={}", cid, desc);
        try {
            FollowUpTask task = followUpTaskService.createTask(cid, desc, LocalDate.parse(dueDate), "AGENT");
            Map<String, Object> data = Map.of("success", true, "taskId", task.getTaskId(),
                    "dueDate", task.getDueDate().toString(), "message", "随访任务创建成功");
            return ToolExecutionOutput.builder().data(data).summary("已创建随访任务")
                    .stateUpdates(Map.of("follow_up_tasks", List.of(data)))
                    .evidence(List.of(ToolEvidence.builder().source("FOLLOW_UP_TASK").summary("已创建随访任务").payload(data).build()))
                    .build();
        } catch (Exception e) {
            log.error("创建随访任务失败", e);
            return toolOutput("follow_up_task_error", Map.of("success", false, "message", "创建任务失败: " + e.getMessage()),
                    "创建随访任务失败", "FOLLOW_UP_TASK");
        }
    }

    private ToolExecutionOutput blockedHighRisk(String method) {
        log.warn("{} 不应该被直接调用", method);
        return ToolExecutionOutput.builder().data(Map.of("blocked", true)).summary("高风险工具不允许直接执行").build();
    }

    private Object triageRedFlags(Map<String, Object> input) {
        List<ChatMessage> msgs = patientService.getChatHistory(str(input, "customerId"), intArg(input, "limit", 20));
        String conv = combineChat(msgs);
        List<String> urgent = findKeywords(conv, List.of("胸痛", "呼吸困难", "胸闷", "心悸", "晕厥", "昏迷", "抽搐", "便血", "呕血"));
        List<String> sameDay = findKeywords(conv, List.of("发热", "持续头晕", "明显加重", "无法进食", "剧烈疼痛", "严重乏力"));
        List<String> caution = findKeywords(conv, List.of("恶心", "呕吐", "腹泻", "睡眠差", "焦虑", "抑郁", "失眠", "食欲差"));
        String level = !urgent.isEmpty() ? "EMERGENCY" : !sameDay.isEmpty() ? "HIGH" : !caution.isEmpty() ? "MEDIUM" : "LOW";
        String window = switch (level) {
            case "EMERGENCY" -> "立即线下就医或急诊";
            case "HIGH" -> "24小时内联系医生";
            case "MEDIUM" -> "48-72小时内随访";
            default -> "常规随访";
        };
        List<String> redFlags = mergeLists(urgent, sameDay, caution);
        return toolOutput("red_flag_triage", map("triageLevel", level, "recommendedWindow", window,
                "requiresImmediateCare", "EMERGENCY".equals(level), "redFlags", redFlags,
                "evidence", buildEvidenceLines(msgs, redFlags), "evidenceSources", List.of("CHAT_HISTORY")),
                "已完成红旗分诊", "CHAT_HISTORY");
    }

    private Object analyzeMedicationAdherence(Map<String, Object> input) {
        String cid = str(input, "customerId");
        List<ChatMessage> msgs = patientService.getChatHistory(cid, intArg(input, "chatLimit", 20));
        List<PrescriptionRecord> rxs = patientService.getPrescriptionHistory(cid, intArg(input, "prescriptionLimit", 10));
        String conv = combineChat(msgs);
        List<String> missed = findKeywords(conv, List.of("漏服", "忘记吃药", "没吃药", "断药"));
        List<String> stop = findKeywords(conv, List.of("停药", "自行停药", "不想吃药"));
        List<String> adjust = findKeywords(conv, List.of("加量", "减量", "自己调药", "换药"));
        String level = (!stop.isEmpty() || !adjust.isEmpty()) ? "HIGH_RISK" : !missed.isEmpty() ? "MEDIUM_RISK" : "STABLE";
        List<String> actions = switch (level) {
            case "HIGH_RISK" -> List.of("尽快由医生确认当前用药执行情况", "不要自行停药或调药");
            case "MEDIUM_RISK" -> List.of("补充近1周漏服频次", "确认是否需要提醒或简化用药计划");
            default -> List.of("继续保持当前记录", "下次随访继续核对用药执行情况");
        };
        return toolOutput("medication_adherence_analysis", map("adherenceLevel", level, "activePrescriptionCount", rxs.size(),
                "missedDoseSignals", missed, "selfAdjustmentSignals", mergeLists(stop, adjust),
                "recommendedActions", actions, "evidence", buildEvidenceLines(msgs, mergeLists(missed, stop, adjust)),
                "evidenceSources", List.of("CHAT_HISTORY", "PRESCRIPTION_HISTORY")), "已完成用药依从性分析", "CHAT_HISTORY");
    }

    private Object assessFollowUpUrgency(Map<String, Object> input) {
        List<ChatMessage> msgs = patientService.getChatHistory(str(input, "customerId"), intArg(input, "limit", 20));
        String conv = combineChat(msgs);
        String lvl = "ROUTINE", win = "常规随访", reason = "当前未见高危或明显恶化信号";
        if (!findKeywords(conv, List.of("胸痛", "呼吸困难", "晕厥", "便血", "呕血")).isEmpty()) {
            lvl = "IMMEDIATE"; win = "立即处理"; reason = "近期聊天中出现急症红旗症状";
        } else if (!findKeywords(conv, List.of("明显加重", "持续头晕", "剧烈疼痛", "停药")).isEmpty()) {
            lvl = "WITHIN_24H"; win = "24小时内"; reason = "近期聊天中出现恶化或用药中断信号";
        } else if (!findKeywords(conv, List.of("失眠", "焦虑", "食欲差", "恶心")).isEmpty()) {
            lvl = "WITHIN_3_DAYS"; win = "3天内"; reason = "近期聊天中有持续不适或情绪睡眠问题";
        }
        return toolOutput("follow_up_urgency_assessment", map("urgencyLevel", lvl, "recommendedWindow", win,
                "reason", reason, "evidence", summarizeRecent(msgs, 3), "evidenceSources", List.of("CHAT_HISTORY")),
                "已完成随访紧急度评估", "CHAT_HISTORY");
    }

    private Object generatePatientEducationPoints(Map<String, Object> input) {
        String topic = str(input, "topic"), risk = (String) input.getOrDefault("riskLevel", "LOW");
        List<HealthKnowledge> list = healthKnowledgeService.getByTopic(topic, 3);
        List<String> pts = new ArrayList<>();
        for (HealthKnowledge k : list) pts.add(abbreviate(k.getContent(), 80));
        if (pts.isEmpty()) pts.add("继续记录症状变化和日常监测数据，如有明显加重及时联系医生。");
        if ("HIGH".equalsIgnoreCase(risk) || "EMERGENCY".equalsIgnoreCase(risk)) {
            pts.add("如出现明显加重或急症信号，应优先线下就医，不要仅依赖线上观察。");
        }
        Map<String, Object> data = map("topic", topic, "riskLevel", risk, "educationPoints", pts.stream().limit(5).toList(),
                "found", !list.isEmpty(), "evidenceSources", list.isEmpty() ? List.of() : List.of("HEALTH_KNOWLEDGE"),
                "evidence", list.stream().limit(3).map(this::knowledgeMetaRow).toList());
        if (list.isEmpty()) {
            return ToolExecutionOutput.builder().data(data).summary("未取得知识证据，仅提供通用安全提示")
                    .stateUpdates(Map.of("patient_education_points", data)).build();
        }
        return toolOutput("patient_education_points", data, "已生成患者教育要点", "HEALTH_KNOWLEDGE");
    }

    private Object checkSelfMonitoringCompleteness(Map<String, Object> input) {
        String cid = str(input, "customerId"); int days = intArg(input, "recentDays", 14);
        PatientProfile profile = patientService.getProfile(cid);
        List<WeightRecord> weights = patientService.getWeightHistory(cid, days);
        List<ChatMessage> msgs = patientService.getChatHistory(cid, 10);
        List<String> present = new ArrayList<>(), missing = new ArrayList<>();
        (profile != null ? present : missing).add("patient_profile");
        (!weights.isEmpty() ? present : missing).add("weight_history");
        (msgs.stream().map(ChatMessage::getMessage).anyMatch(t -> !findKeywords(t, SYMPTOM_KEYWORDS).isEmpty()) ? present : missing).add("symptom_notes");
        (!msgs.isEmpty() ? present : missing).add("chat_follow_up");
        List<String> reqs = missing.stream().map(m -> switch (m) {
            case "patient_profile" -> "补充当前身高、体重目标和既往慢病信息";
            case "weight_history" -> "补充近7到14天体重记录";
            case "symptom_notes" -> "补充症状出现时间、持续时长和变化趋势";
            case "chat_follow_up" -> "补充最近执行情况、饮食运动和主观不适";
            default -> "补充相关随访数据";
        }).toList();
        return toolOutput("self_monitoring_completeness", map("recentDays", days, "presentDataTypes", present,
                "missingDataTypes", missing, "isComplete", missing.isEmpty(), "recommendedRequests", reqs,
                "evidenceSources", List.of("PATIENT_PROFILE", "WEIGHT_HISTORY", "CHAT_HISTORY")),
                "已完成自我监测完整性检查", "PATIENT_PROFILE");
    }

    private Object screenMentalHealthRisk(Map<String, Object> input) {
        List<ChatMessage> msgs = patientService.getChatHistory(str(input, "customerId"), intArg(input, "limit", 20));
        String conv = combineChat(msgs);
        List<String> crisis = findKeywords(conv, List.of("轻生", "自杀", "不想活", "结束自己"));
        List<String> high = findKeywords(conv, List.of("抑郁", "绝望", "崩溃"));
        List<String> medium = findKeywords(conv, List.of("焦虑", "失眠", "心烦", "压力大"));
        String risk = !crisis.isEmpty() ? "CRISIS" : !high.isEmpty() ? "HIGH" : !medium.isEmpty() ? "MEDIUM" : "LOW";
        List<String> flags = mergeLists(crisis, high, medium);
        List<String> actions = switch (risk) {
            case "CRISIS" -> List.of("立即转人工医生处理", "必要时建议患者尽快联系紧急支持资源");
            case "HIGH" -> List.of("尽快由医生进一步评估心理状态", "补充睡眠、食欲和情绪持续时间");
            case "MEDIUM" -> List.of("下一轮随访继续跟进情绪和睡眠变化", "补充压力来源和持续时间");
            default -> List.of("当前未见明显心理高风险信号，继续常规观察");
        };
        return toolOutput("mental_health_risk_screen", map("riskLevel", risk, "flags", flags, "recommendedActions", actions,
                "evidence", buildEvidenceLines(msgs, flags), "evidenceSources", List.of("CHAT_HISTORY")),
                "已完成心理风险筛查", "CHAT_HISTORY");
    }

    @SuppressWarnings("unchecked")
    private Object recommendFollowUpDataRequests(Map<String, Object> input) {
        String cid = str(input, "customerId"), taskType = (String) input.getOrDefault("taskType", "");
        ToolExecutionOutput comp = (ToolExecutionOutput) checkSelfMonitoringCompleteness(Map.of("customerId", cid, "recentDays", 14));
        Map<String, Object> compData = comp.getData() instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        List<String> missing = (List<String>) compData.getOrDefault("missingDataTypes", List.of());
        List<Map<String, Object>> reqs = new ArrayList<>();
        for (String item : missing) {
            reqs.add(switch (item) {
                case "patient_profile" -> Map.of("field", "patient_profile", "question", "请补充目前的基础档案信息，包括身高、当前体重、目标体重和既往慢病。", "reason", "缺少基础档案，难以判断风险和随访优先级");
                case "weight_history" -> Map.of("field", "weight_history", "question", "请补充近7到14天的体重记录，最好带日期。", "reason", "缺少近期体重趋势，无法判断是否恶化或进入平台期");
                case "symptom_notes" -> Map.of("field", "symptom_notes", "question", "请补充症状从什么时候开始、持续多久、有没有明显加重或缓解。", "reason", "缺少症状时间线，难以判断风险");
                case "chat_follow_up" -> Map.of("field", "chat_follow_up", "question", "请补充最近几天的饮食、运动、睡眠和主观不适变化。", "reason", "缺少随访执行情况，不利于生成下一步建议");
                default -> Map.of("field", item, "question", "请补充当前缺失的关键信息。", "reason", "当前任务 " + taskType + " 仍存在信息缺口");
            });
        }
        if (reqs.isEmpty()) reqs.add(Map.of("field", "recent_symptom_update", "question", "请继续保持近3天的症状与执行情况记录，后续随访可直接复用。", "reason", "当前关键数据已较完整"));
        return toolOutput("follow_up_data_requests", map("taskType", taskType, "requests", reqs,
                "evidenceSources", List.of("PATIENT_PROFILE", "WEIGHT_HISTORY", "CHAT_HISTORY")),
                "已生成下一轮随访数据补充建议", "PATIENT_PROFILE");
    }

    private ToolExecutionOutput toolOutput(String slot, Object data, String summary, String source) {
        return toolOutput(slot, data, summary, source, data);
    }

    private ToolExecutionOutput toolOutput(String slot, Object data, String summary, String source, Object payload) {
        return ToolExecutionOutput.builder().data(data).summary(summary).stateUpdates(Map.of(slot, data))
                .evidence(List.of(ToolEvidence.builder().source(source).summary(summary).payload(payload).build())).build();
    }

    private String combineChat(List<ChatMessage> msgs) {
        return msgs.stream().sorted(Comparator.comparing(ChatMessage::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(ChatMessage::getMessage).filter(Objects::nonNull).collect(Collectors.joining("；"));
    }

    private List<String> findKeywords(String text, List<String> keywords) {
        return (text == null || text.isBlank()) ? List.of() : keywords.stream().filter(text::contains).distinct().toList();
    }

    @SafeVarargs
    private final List<String> mergeLists(List<String>... lists) {
        return Arrays.stream(lists).filter(Objects::nonNull).flatMap(Collection::stream).distinct().toList();
    }

    private List<Map<String, Object>> detectSymptoms(List<ChatMessage> msgs) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ChatMessage m : msgs) {
            if (m.getMessage() == null || m.getMessage().isBlank()) continue;
            String text = m.getMessage();
            for (String s : SYMPTOM_KEYWORDS) {
                if (text.contains(s)) {
                    String onset = text.contains("今天") ? "今天" : text.contains("昨") ? "昨天"
                            : (text.contains("近几天") || text.contains("这几天")) ? "近几天"
                            : text.contains("一周") ? "近一周"
                            : (m.getCreatedAt() != null ? m.getCreatedAt().toLocalDate().toString() : "时间未明确");
                    out.add(map("symptom", s, "onset", onset,
                            "trend", containsAny(text, "加重", "更严重") ? "加重" : containsAny(text, "缓解", "好转") ? "缓解" : "波动/未明确",
                            "severity", containsAny(text, "剧烈", "严重", "明显") ? "重" : containsAny(text, "轻微", "一点") ? "轻" : "中等/未明确",
                            "frequency", containsAny(text, "一直", "持续") ? "持续" : text.contains("偶尔") ? "偶发" : text.contains("每天") ? "每日" : "未明确",
                            "trigger", firstMatch(text, List.of("进食后", "运动后", "熬夜后", "停药后", "加班后", "情绪波动后")),
                            "relievingFactor", firstMatch(text, List.of("休息后缓解", "喝水后缓解", "进食后缓解", "服药后缓解")),
                            "evidence", abbreviate(text, 60)));
                }
            }
        }
        return out.stream().distinct().toList();
    }

    private List<String> buildEvidenceLines(List<ChatMessage> msgs, List<String> keywords) {
        if (msgs == null || msgs.isEmpty()) return List.of("近期无聊天证据");
        if (keywords == null || keywords.isEmpty()) return summarizeRecent(msgs, 2);
        return msgs.stream().map(ChatMessage::getMessage).filter(Objects::nonNull)
                .filter(m -> keywords.stream().anyMatch(m::contains)).map(m -> abbreviate(m, 80)).distinct().limit(3).toList();
    }

    private List<String> summarizeRecent(List<ChatMessage> msgs, int limit) {
        return msgs.stream().sorted(Comparator.comparing(ChatMessage::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(Math.max(1, limit)).map(ChatMessage::getMessage).filter(Objects::nonNull).map(m -> abbreviate(m, 80)).toList();
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static boolean containsAny(String t, String... keys) { return Arrays.stream(keys).anyMatch(t::contains); }
    private static String firstMatch(String t, List<String> keys) { return keys.stream().filter(t::contains).findFirst().orElse("未明确"); }
    private static String str(Map<String, Object> in, String k) { return (String) in.get(k); }
    private static int intArg(Map<String, Object> in, String k, int d) { return (Integer) in.getOrDefault(k, d); }
    private static String orEmpty(String s) { return s != null ? s : ""; }
    private String abbreviate(String text, int max) { return text == null || text.length() <= max ? text : text.substring(0, Math.max(16, max)) + "..."; }
}
