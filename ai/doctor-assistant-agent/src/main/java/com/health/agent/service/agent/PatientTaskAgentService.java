package com.health.agent.service.agent;

import com.alibaba.fastjson2.JSON;
import com.health.agent.config.DoctorAgentPlatformProperties;
import com.health.agent.dto.agent.AgentExecutionCommand;
import com.health.agent.dto.patient.*;
import com.health.agent.engine.ReActAgentEngine;
import com.health.agent.engine.ReActPromptBuilder;
import com.health.agent.learning.enums.AgentOutcomeLabel;
import com.health.agent.learning.model.AgentRunOutcome;
import com.health.agent.learning.service.AgentOutcomeAttributionService;
import com.health.agent.learning.service.AgentOutcomeRecorder;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.model.*;
import com.health.agent.safety.MedicalSafetyService;
import com.lx.governance.agentplatform.model.PlatformOutcomeMode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@Slf4j
@Service
public class PatientTaskAgentService {
    private final PatientTaskSafetyService safetyService;
    private final AgentSessionService sessionService;
    private final AgentSessionWorkflowService workflowService;
    private final MedicalSafetyService medicalSafetyService;
    private final ReActAgentEngine agentEngine;
    private final PatientTaskAgentResultMapper resultMapper;
    private final PatientReplyComposer patientReplyComposer;
    private final PendingTaskService pendingTaskService;
    private final DoctorPlatformRunPersistenceService platformRunPersistenceService;
    private final DoctorAgentPlatformProperties platformProperties;
    private final AgentMetrics agentMetrics;
    private final AgentOutcomeRecorder outcomeRecorder;
    private final AgentOutcomeAttributionService attributionService;

    public PatientTaskAgentService(PatientTaskSafetyService safetyService) {
        this(safetyService, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Autowired
    public PatientTaskAgentService(
            PatientTaskSafetyService safetyService, AgentSessionService sessionService,
            AgentSessionWorkflowService workflowService, MedicalSafetyService medicalSafetyService,
            ReActAgentEngine agentEngine, PatientTaskAgentResultMapper resultMapper,
            PatientReplyComposer patientReplyComposer, PendingTaskService pendingTaskService,
            DoctorPlatformRunPersistenceService platformRunPersistenceService,
            DoctorAgentPlatformProperties platformProperties, AgentMetrics agentMetrics) {
        this(safetyService, sessionService, workflowService, medicalSafetyService, agentEngine, resultMapper,
                patientReplyComposer, pendingTaskService, platformRunPersistenceService, platformProperties,
                agentMetrics, null, null);
    }

    public PatientTaskAgentService(
            PatientTaskSafetyService safetyService, AgentSessionService sessionService,
            AgentSessionWorkflowService workflowService, MedicalSafetyService medicalSafetyService,
            ReActAgentEngine agentEngine, PatientTaskAgentResultMapper resultMapper,
            PatientReplyComposer patientReplyComposer, PendingTaskService pendingTaskService,
            DoctorPlatformRunPersistenceService platformRunPersistenceService,
            DoctorAgentPlatformProperties platformProperties, AgentMetrics agentMetrics,
            AgentOutcomeRecorder outcomeRecorder, AgentOutcomeAttributionService attributionService) {
        this.safetyService = safetyService; this.sessionService = sessionService; this.workflowService = workflowService;
        this.medicalSafetyService = medicalSafetyService; this.agentEngine = agentEngine; this.resultMapper = resultMapper;
        this.patientReplyComposer = patientReplyComposer; this.pendingTaskService = pendingTaskService;
        this.platformRunPersistenceService = platformRunPersistenceService; this.platformProperties = platformProperties;
        this.agentMetrics = agentMetrics; this.outcomeRecorder = outcomeRecorder; this.attributionService = attributionService;
    }

    public DoctorAssistantTaskResponse analyze(DoctorAssistantTaskRequest request) {
        return analyzeInternal(request, null);
    }

    public DoctorAssistantTaskResponse analyzeStream(DoctorAssistantTaskRequest request, Consumer<AgentStreamEvent> eventSink) {
        DoctorAssistantTaskResponse response = analyzeInternal(request, eventSink);
        // ReAct 过程事件与模板兜底完成后，最后追加一帧 TASK_RESULT 供上游网关解析为患者侧输出
        if (eventSink != null && response != null) {
            eventSink.accept(AgentStreamEvent.builder().sessionId(response.getAgentSessionId()).step(0)
                    .type(AgentStreamEventType.TASK_RESULT).data(response).timestamp(LocalDateTime.now()).build());
        }
        return response;
    }

    public DoctorAssistantTaskResponse buildEntryRejectedResponse(
            DoctorAssistantTaskRequest req, String fallbackReason, String errorMessage) {
        return DoctorAssistantTaskResponse.builder().taskId(buildTaskId(req))
                .conversationId(req != null ? req.getConversationId() : null)
                .correlationId(req != null ? req.getCorrelationId() : null)
                .taskType(req != null ? req.getTaskType() : null).status(DoctorAssistantTaskStatus.SKIPPED)
                .executionPath("ENTRY_GUARD").agentExecutionStatus("REJECTED").fallbackReason(fallbackReason)
                .needsHumanReview(Boolean.FALSE).errorMessage(errorMessage).build();
    }

    private DoctorAssistantTaskResponse analyzeInternal(DoctorAssistantTaskRequest request, Consumer<AgentStreamEvent> sink) {
        // 校验 1：任务类型缺失或为 NONE 时直接跳过，不进入 Agent 推理
        if (request == null || request.getTaskType() == null || request.getTaskType() == TaskType.NONE) {
            return DoctorAssistantTaskResponse.builder().status(DoctorAssistantTaskStatus.SKIPPED)
                    .taskType(TaskType.NONE).errorMessage("未提供可执行的患者来源任务类型").build();
        }
        AgentExecutionCommand cmd = request.toExecutionCommand();
        // 校验 2：ReAct 引擎不可用时按配置走模板兜底或直接返回 ERROR
        if (agentEngine == null) {
            log.warn("患者来源任务分析未接入真实 Agent，引擎为空，回退模板分析 - taskType: {}, conversationId: {}, correlationId: {}",
                    cmd.getTaskType(), cmd.getConversationId(), cmd.getCorrelationId());
            return fallbackOrFailure(request, cmd, null, "AGENT_NOT_AVAILABLE", "真实 Agent 未启用，且当前关闭模板兜底");
        }
        try {
            // 通过真实 ReAct 流式引擎执行多步推理与工具调用，实时把过程事件透传给 sink
            AgentResult res = agentEngine.executeStream(cmd, ev -> { if (sink != null && ev != null) sink.accept(ev); });
            if (res == null) {
                log.warn("真实 Agent 返回为空，回退模板分析 - taskType: {}, conversationId: {}, correlationId: {}",
                        cmd.getTaskType(), cmd.getConversationId(), cmd.getCorrelationId());
                return fallbackOrFailure(request, cmd, null, "AGENT_RESULT_NULL", "真实 Agent 返回为空，且当前关闭模板兜底");
            }
            // Agent 遇到 ERROR 或达到 MAX_STEPS 未稳定收敛时触发模板兜底，确保患者侧有安全边界结果
            if (res.getStatus() == ResultStatus.ERROR || res.getStatus() == ResultStatus.MAX_STEPS) {
                log.warn("真实 Agent 未稳定收敛，回退模板分析 - status: {}, conversationId: {}, correlationId: {}",
                        res.getStatus(), cmd.getConversationId(), cmd.getCorrelationId());
                return fallbackOrFailure(request, cmd, res, "AGENT_STATUS_" + res.getStatus().name(), "真实 Agent 未稳定收敛，且当前关闭模板兜底");
            }
            return buildAgentBackedResponse(request, cmd, res);
        } catch (Exception e) {
            log.error("患者来源任务调用真实 Agent 失败，回退模板分析 - conversationId: {}, correlationId: {}",
                    cmd.getConversationId(), cmd.getCorrelationId(), e);
            return fallbackOrFailure(request, cmd, null, "AGENT_EXCEPTION", "真实 Agent 执行异常，且当前关闭模板兜底");
        }
    }

    private DoctorAssistantTaskResponse fallbackOrFailure(
            DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, AgentResult failed, String reason, String errMsg) {
        if (platformProperties != null && !platformProperties.isFallbackToTemplateOnAgentError()) {
            return DoctorAssistantTaskResponse.builder().taskId(buildTaskId(req))
                    .conversationId(req.getConversationId()).correlationId(req.getCorrelationId()).taskType(cmd.getTaskType())
                    .status(DoctorAssistantTaskStatus.ERROR).executionPath("AGENT").agentExecutionStatus("FAILED")
                    .fallbackReason(reason).needsHumanReview(Boolean.FALSE).errorMessage(errMsg)
                    .traceContext(resultMapper != null ? resultMapper.toTraceContext(req, cmd, null, null, null) : null).build();
        }
        if (failed != null) markFallbackUsed(failed, cmd);
        return analyzeWithTemplateFallback(req, cmd, reason);
    }

    private DoctorAssistantTaskResponse analyzeWithTemplateFallback(
            DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, String fallbackReason) {
        String taskId = buildTaskId(req);
        boolean persist = sessionService != null && workflowService != null;
        String goal = def(cmd.getGoal(), "患者来源任务: " + cmd.getTaskType().name());
        AgentSession session = persist ? sessionService.createSession(cmd.getCustomerId(), cmd.getDoctorId(), goal, req.getConversationId()) : null;
        String sessionId = session != null ? String.valueOf(session.getId()) : "patient-agent-" + taskId;
        boolean highRisk = containsHighRiskSignal(cmd.getPatientMessage());
        StructuredTaskResult res = buildTemplateStructuredResult(req, cmd, highRisk);
        SafetyOutcome outcome = applyPatientSafety(cmd.getTaskType(), res, highRisk || cmd.getTaskType() == TaskType.RISK_STRATIFICATION_AND_ESCALATION);

        AgentContext ctx = buildContext(req, goal, res);
        List<Step> history = new ArrayList<>(List.of(Step.thought("已针对患者来源任务生成结构化分析。"),
                Step.observation("患者消息: " + req.getPatientMessage()), Step.observation("结构化摘要: " + res.getSummary()),
                Step.observation("患者可见回复: " + outcome.reply())));
        if (outcome.needsReview()) history.add(Step.observation("已转入医生人工复核队列。"));
        List<Message> msgs = List.of(Message.user(req.getPatientMessage()), Message.assistant(outcome.reply()));

        DoctorAssistantPendingTaskPayload pending = null;
        if (outcome.needsReview()) {
            PendingTask pt = PendingTask.builder().agentSessionId(sessionId).customerId(cmd.getCustomerId()).doctorId(cmd.getDoctorId())
                    .toolName("patient_follow_up_review").toolDescription("患者来源任务需要医生进一步确认")
                    .inputJson(JSON.toJSONString(Map.of("taskType", cmd.getTaskType().name(), "patientMessage", cmd.getPatientMessage(), "structuredResult", res)))
                    .reason("高风险/需人工复核的患者来源任务").status(TaskStatus.PENDING.name())
                    .createdAt(LocalDateTime.now()).expireAt(LocalDateTime.now().plusHours(1)).build();
            if (persist) {
                pt = workflowService.pauseSessionForApproval(sessionId, history, msgs, ctx, pt, goal,
                        AgentResult.pendingApproval(sessionId, pt, history, history.size()), history.size(), 0L);
                persistRun(session, List.of(pt), req.getConversationId(), PlatformOutcomeMode.PENDING_APPROVAL, "PATIENT_TASK_TEMPLATE_FALLBACK", fallbackReason);
            }
            pending = resultMapper.toPendingTaskPayload(pt, taskId);
        } else if (persist) {
            workflowService.completeSession(sessionId, req.getCustomerId(), cmd.getDoctorId(), goal, history, ctx,
                    AgentResult.success(sessionId, toFinalAnswer(res), history, history.size()), history.size(), 0L);
            persistRun(sessionService.getById(sessionId), List.of(), req.getConversationId(),
                    PlatformOutcomeMode.AGENT_RESULT, "PATIENT_TASK_TEMPLATE_FALLBACK", fallbackReason);
        }
        log.info("患者来源任务分析完成 - taskType: {}, taskId: {}, conversationId: {}, correlationId: {}, sessionId: {}",
                cmd.getTaskType(), taskId, req.getConversationId(), req.getCorrelationId(), sessionId);
        return assembleResponse(req, cmd, taskId, sessionId, res, outcome, pending,
                outcome.needsReview() ? DoctorAssistantTaskStatus.PENDING_APPROVAL : DoctorAssistantTaskStatus.SUCCESS,
                "TEMPLATE_FALLBACK", "FALLBACK", fallbackReason);
    }

    private DoctorAssistantTaskResponse buildAgentBackedResponse(
            DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, AgentResult agentRes) {
        String taskId = buildTaskId(req);
        boolean highRisk = containsHighRiskSignal(cmd.getPatientMessage());
        StructuredTaskResult res = resultMapper.toStructuredTaskResult(agentRes.getStructuredFinalAnswer(),
                buildTemplateStructuredResult(req, cmd, highRisk), cmd);
        DoctorAssistantPendingTaskPayload pending = resultMapper.toPendingTaskPayload(agentRes.getPendingTask(), taskId);
        SafetyOutcome outcome = applyPatientSafety(cmd.getTaskType(), res,
                agentRes.getStatus() == ResultStatus.PENDING_APPROVAL || highRisk || cmd.getTaskType() == TaskType.RISK_STRATIFICATION_AND_ESCALATION);
        String sessionId = def(agentRes.getSessionId(), "patient-agent-" + taskId);
        if (platformRunPersistenceService != null && sessionService != null && agentRes.getSessionId() != null) {
            AgentSession session = sessionService.getById(sessionId);
            if (session != null) {
                persistRun(session, pendingTaskService != null ? pendingTaskService.listBySession(sessionId) : List.of(),
                        req.getConversationId(), agentRes.getStatus() == ResultStatus.PENDING_APPROVAL
                                ? PlatformOutcomeMode.PENDING_APPROVAL : PlatformOutcomeMode.AGENT_RESULT,
                        "PATIENT_TASK_AGENT", null);
            }
        }
        String agentStatus = agentRes.getStatus() != null ? agentRes.getStatus().name() : "UNKNOWN";
        log.info("患者来源任务真实 Agent 执行完成 - taskType: {}, taskId: {}, conversationId: {}, correlationId: {}, sessionId: {}, status: {}",
                cmd.getTaskType(), taskId, req.getConversationId(), req.getCorrelationId(), sessionId, agentRes.getStatus());
        return assembleResponse(req, cmd, taskId, sessionId, res, outcome, pending,
                resultMapper.toTaskStatus(agentRes, outcome.needsReview()), "AGENT", agentStatus, null);
    }

    private SafetyOutcome applyPatientSafety(TaskType type, StructuredTaskResult res, boolean needsReview) {
        String candidate = patientReplyComposer != null ? patientReplyComposer.composeCandidateReply(type, res, needsReview)
                : fallbackCandidateReply(type, res, needsReview);
        var sr = safetyService.sanitize(candidate, res, needsReview);
        if (sr.blocked()) {
            needsReview = true;
            res.setNeedsAttention(Boolean.TRUE);
            res.setRiskLevel("HIGH");
            res.getUncertainties().add("触发患者侧安全拦截: " + sr.category());
        }
        List<PatientVisibleEvidence> vis = (patientReplyComposer == null || sr.blocked())
                ? List.of() : patientReplyComposer.buildPatientVisibleEvidence(res);
        if (agentMetrics != null) {
            String tn = type != null ? type.name() : "UNKNOWN";
            int sc = res != null && res.getEvidenceDetails() != null ? res.getEvidenceDetails().size() : 0;
            agentMetrics.recordEvidenceUsage("structured_result", tn, sc, sr.blocked());
            agentMetrics.recordEvidenceUsage("patient_visible", tn, vis.size(), sr.blocked());
        }
        return new SafetyOutcome(needsReview, sr.reply(), vis);
    }

    private DoctorAssistantTaskResponse assembleResponse(
            DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, String taskId, String sessionId,
            StructuredTaskResult res, SafetyOutcome safety, DoctorAssistantPendingTaskPayload pending,
            DoctorAssistantTaskStatus status, String execPath, String agentStatus, String fallbackReason) {
        return DoctorAssistantTaskResponse.builder()
                .agentSessionId(sessionId).taskId(taskId).conversationId(req.getConversationId()).correlationId(req.getCorrelationId())
                .status(status).taskType(cmd.getTaskType()).patientSafeReply(safety.reply())
                .patientVisibleEvidence(safety.visibleEvidence()).structuredResult(res)
                .doctorWorkbenchPayload(resultMapper.toDoctorWorkbenchPayload(req, cmd, taskId, sessionId, res,
                        safety.visibleEvidence(), safety.needsReview(), pending, execPath, agentStatus, fallbackReason))
                .platformWorkbenchPayload(resultMapper.toPlatformWorkbenchPayload(req, cmd, taskId, sessionId, res,
                        safety.needsReview(), pending, execPath, agentStatus, fallbackReason))
                .traceContext(resultMapper.toTraceContext(req, cmd, sessionId, sessionId, pending != null ? pending.getToolName() : null))
                .executionPath(execPath).agentExecutionStatus(agentStatus).fallbackReason(fallbackReason)
                .needsHumanReview(safety.needsReview()).pendingTask(pending).build();
    }

    private void persistRun(AgentSession s, List<PendingTask> tasks, String convId, PlatformOutcomeMode mode, String src, String reason) {
        if (platformRunPersistenceService != null && s != null) platformRunPersistenceService.persistPatientTaskRun(s, tasks, convId, mode, src, reason);
    }

    private void markFallbackUsed(AgentResult res, AgentExecutionCommand cmd) {
        if (outcomeRecorder == null || res == null || res.getSessionId() == null) return;
        outcomeRecorder.createOrUpdate(AgentRunOutcome.builder().runId(res.getSessionId()).sessionId(res.getSessionId())
                .scene(ReActPromptBuilder.DOCTOR_SCENE)
                .taskType(cmd != null && cmd.getTaskType() != null ? cmd.getTaskType().name() : null)
                .customerId(cmd != null ? cmd.getCustomerId() : null).doctorId(cmd != null ? cmd.getDoctorId() : null)
                .outcomeLabel(AgentOutcomeLabel.SUCCESS_WITH_FALLBACK).fallbackUsed(Boolean.TRUE).build());
        if (attributionService != null) attributionService.recompute(res.getSessionId());
    }

    private String fallbackCandidateReply(TaskType type, StructuredTaskResult res, boolean needsReview) {
        return switch (type) {
            case PATIENT_FOLLOW_UP_ANALYSIS -> "我先帮你整理了这次随访里最需要关注的信息，建议继续补充近几天的关键数据和变化情况。"
                    + (needsReview ? " 这部分也会同步给医生进一步查看。" : "");
            case RISK_STRATIFICATION_AND_ESCALATION -> "结合你刚才提供的情况，建议尽快联系医生进一步评估；如果症状明显加重，请及时线下就医。";
            case NEXT_FOLLOW_UP_ACTION_RECOMMENDATION -> "下一步建议先补充最近几天的监测结果、症状变化和执行情况，再结合医生意见安排后续随访。";
            default -> res != null && res.getSummary() != null ? res.getSummary() : "已收到你的情况，我们会继续谨慎评估。";
        };
    }

    private AgentContext buildContext(DoctorAssistantTaskRequest req, String goal, StructuredTaskResult res) {
        AgentContext ctx = AgentContext.initialize(req.getCustomerId(), req.getDoctorId(), goal);
        ctx.putSlot("patient_task_request", Map.of("taskType", req.getTaskType().name(),
                "conversationId", req.getConversationId(), "correlationId", req.getCorrelationId()), "PATIENT_TASK_AGENT");
        if (req.getSessionContext() != null && !req.getSessionContext().isEmpty()) ctx.putSlot("session_context", req.getSessionContext(), "AI_CHAT_SESSION_CONTEXT");
        if (req.getProfileSnapshot() != null && !req.getProfileSnapshot().isEmpty()) ctx.putSlot("profile_snapshot", req.getProfileSnapshot(), "PROFILE_SNAPSHOT");
        if (req.getMemorySnapshot() != null) ctx.putSlot("memory_snapshot", req.getMemorySnapshot(), "AI_CHAT_MEMORY");
        ctx.putSlot("patient_task_result", res, "PATIENT_TASK_AGENT");
        ctx.addEvidence("patient_task_analysis", "PATIENT_MESSAGE", req.getPatientMessage(),
                Map.of("taskType", req.getTaskType().name(), "conversationId", req.getConversationId()));
        return ctx;
    }

    private StructuredFinalAnswer toFinalAnswer(StructuredTaskResult r) {
        return StructuredFinalAnswer.builder().summary(r.getSummary()).riskLevel(r.getRiskLevel())
                .needsAttention(Boolean.TRUE.equals(r.getNeedsAttention())).keyFindings(r.getKeyFindings())
                .recommendedActions(r.getRecommendedActions()).uncertainties(r.getUncertainties())
                .supportingEvidence(r.getSupportingEvidence()).evidenceSources(r.getEvidenceSources())
                .inferences(r.getInferences()).evidenceDetails(r.getEvidenceDetails()).build();
    }

    private StructuredTaskResult buildTemplateStructuredResult(DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, boolean highRisk) {
        return switch (cmd.getTaskType()) {
            case PATIENT_FOLLOW_UP_ANALYSIS -> {
                MemorySnapshot mem = req.getMemorySnapshot();
                String phase = req.getSessionContext() != null && req.getSessionContext().get("conversationPhase") != null
                        ? String.valueOf(req.getSessionContext().get("conversationPhase")) : null;
                yield tpl("基于当前会话阶段、画像快照和历史记忆，已形成患者随访分析摘要。", highRisk ? "HIGH" : "MEDIUM", true,
                        List.of("当前对话阶段: " + def(phase, "unknown"),
                                "已纳入短期记忆 " + (mem != null ? mem.getShortTermMemories().size() : 0) + " 条、长期记忆 "
                                        + (mem != null ? mem.getLongTermMemories().size() : 0) + " 条", "患者本轮消息已与历史随访上下文合并分析"),
                        List.of("继续补充近一周关键监测数据", "结合医生建议复核近期症状与执行情况"),
                        "仍需结合线下检查或医生复核确认最终结论",
                        List.of("SESSION_CONTEXT_AVAILABLE", "MEMORY_SNAPSHOT_ATTACHED"),
                        List.of("AI_CHAT_SESSION_CONTEXT", "AI_CHAT_MEMORY_SNAPSHOT"), "适合进入结构化随访分析链路",
                        "已结合当前会话阶段与历史随访上下文进行分析。", "FOLLOW_UP_TEMPLATE", "患者随访分析模板", "当前会话阶段、画像快照和历史记忆已纳入分析。");
            }
            case RISK_STRATIFICATION_AND_ESCALATION -> tpl(
                    highRisk ? "检测到高风险信号，建议立即转人工医生评估。" : "当前风险可先按中等风险纳入人工复核队列。",
                    highRisk ? "HIGH" : "MEDIUM", true,
                    List.of(highRisk ? "消息中包含高危症状或紧急信号" : "当前未见急危重词，但已达到升级分析阈值", "患者来源任务不直接对外暴露内部分层细节"),
                    List.of("尽快由医生或健康管理师人工复核", "必要时指导患者线下就医"),
                    "线上信息无法替代医生面对面评估",
                    List.of("PATIENT_MESSAGE_TRIGGERED", "TASK_TYPE_RISK_STRATIFICATION"),
                    List.of("PATIENT_MESSAGE", "TRIGGER_DECISION"), "当前任务应优先保障人工接管",
                    "当前任务已命中风险升级模板。", "RISK_TEMPLATE", "风险升级判断模板", "患者消息与升级规则共同触发人工复核。");
            case NEXT_FOLLOW_UP_ACTION_RECOMMENDATION -> {
                String topic = req.getSessionContext() != null && req.getSessionContext().get("currentTopic") != null
                        ? String.valueOf(req.getSessionContext().get("currentTopic")) : null;
                yield tpl("已为当前患者对话生成保守的下一步随访动作建议。", highRisk ? "HIGH" : "LOW", highRisk,
                        List.of("当前主题: " + def(topic, "未明确"), "建议优先收集新增症状、监测值和执行偏差"),
                        List.of("补充近 3-7 天监测数据", "确认是否存在新发不适或执行中断", highRisk ? "立即联系医生进一步评估" : "在医生建议下安排下一次随访"),
                        "具体随访频率仍需结合医生计划确认",
                        List.of("SESSION_TOPIC_AVAILABLE", "FOLLOW_UP_ACTION_TEMPLATE"),
                        List.of("AI_CHAT_SESSION_CONTEXT", "PATIENT_TASK_AGENT"), "当前适合给出保守型下一步动作建议",
                        "当前建议来自随访动作模板与会话主题。", "FOLLOW_UP_ACTION_TEMPLATE", "下一步随访建议模板", "基于当前主题生成保守型随访动作建议。");
            }
            default -> StructuredTaskResult.builder().summary("当前任务类型尚未支持").riskLevel("LOW").needsAttention(false)
                    .supportingEvidence(List.of("TASK_TYPE_NOT_SUPPORTED")).evidenceSources(List.of("PATIENT_TASK_AGENT"))
                    .evidenceDetails(List.of(StructuredEvidenceItem.builder().summary("当前任务类型尚未支持").source("PATIENT_TASK_AGENT")
                            .evidenceType("TASK_TEMPLATE").upstream(false).title("患者任务分析模板").trustLevel("MEDIUM").build())).build();
        };
    }

    private StructuredTaskResult tpl(String sum, String risk, boolean att, List<String> find, List<String> act,
                                     String unc, List<String> ev, List<String> src, String inf,
                                     String evSum, String evSrc, String title, String snip) {
        return StructuredTaskResult.builder().summary(sum).riskLevel(risk).needsAttention(att)
                .keyFindings(find).recommendedActions(act).uncertainties(new ArrayList<>(List.of(unc)))
                .supportingEvidence(ev).evidenceSources(src).inferences(List.of(inf))
                .evidenceDetails(List.of(StructuredEvidenceItem.builder().summary(evSum).source(evSrc)
                        .evidenceType("TASK_TEMPLATE").upstream(false).title(title).snippet(snip).trustLevel("MEDIUM").build())).build();
    }

    private boolean containsHighRiskSignal(String msg) {
        return medicalSafetyService != null && (medicalSafetyService.hasEmergencySignal(msg) || medicalSafetyService.hasPrescriptionRisk(msg));
    }

    private String buildTaskId(DoctorAssistantTaskRequest req) {
        String seed = def(req.getConversationId(), UUID.randomUUID().toString())
                + "|" + def(req.getCorrelationId(), "no-correlation") + "|" + req.getTaskType().name();
        return Integer.toHexString(seed.hashCode());
    }

    private String def(String v, String fb) { return v == null || v.isBlank() ? fb : v; }
    private record SafetyOutcome(boolean needsReview, String reply, List<PatientVisibleEvidence> visibleEvidence) {}
}
