package com.health.agent.service.agent;

import com.health.agent.dto.agent.AgentExecutionCommand;
import com.health.agent.dto.patient.*;
import com.health.agent.model.AgentResult;
import com.health.agent.model.PendingTask;
import com.health.agent.model.StructuredEvidenceItem;
import com.health.agent.model.StructuredFinalAnswer;
import com.lx.governance.agentplatform.model.*;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

import static com.health.agent.service.agent.PlatformMappingSupport.linkedMap;
import static com.health.agent.service.agent.PlatformMappingSupport.toEpochMillis;

@Component
public class PatientTaskAgentResultMapper {
    private static final Set<String> UPSTREAM_SOURCES = Set.of(
            "AI_CHAT_SESSION_CONTEXT", "PROFILE_SNAPSHOT", "AI_CHAT_MEMORY", "TRIGGER_DECISION");

    public StructuredTaskResult toStructuredTaskResult(StructuredFinalAnswer ans, StructuredTaskResult fb) {
        return toStructuredTaskResult(ans, fb, null);
    }

    public StructuredTaskResult toStructuredTaskResult(StructuredFinalAnswer ans, StructuredTaskResult fb, AgentExecutionCommand cmd) {
        StructuredTaskResult base = ans == null ? fb : StructuredTaskResult.builder()
                .summary(def(ans.getSummary(), fb != null ? fb.getSummary() : ""))
                .riskLevel(def(ans.getRiskLevel(), fb != null ? fb.getRiskLevel() : "MEDIUM"))
                .needsAttention(ans.isNeedsAttention() || (fb != null && Boolean.TRUE.equals(fb.getNeedsAttention())))
                .keyFindings(copyList(ans.getKeyFindings(), fb != null ? fb.getKeyFindings() : List.of()))
                .recommendedActions(copyList(ans.getRecommendedActions(), fb != null ? fb.getRecommendedActions() : List.of()))
                .uncertainties(copyList(ans.getUncertainties(), fb != null ? fb.getUncertainties() : List.of()))
                .supportingEvidence(copyList(ans.getSupportingEvidence(), fb != null ? fb.getSupportingEvidence() : List.of()))
                .evidenceSources(copyList(ans.getEvidenceSources(), fb != null ? fb.getEvidenceSources() : List.of()))
                .inferences(copyList(ans.getInferences(), fb != null ? fb.getInferences() : List.of()))
                .evidenceDetails(copyDetails(ans.getEvidenceDetails(), fb != null ? fb.getEvidenceDetails() : List.of())).build();
        return enrich(base, cmd);
    }

    public DoctorAssistantPendingTaskPayload toPendingTaskPayload(PendingTask pt, String taskId) {
        if (pt == null) return null;
        Long expireAt = toEpochMillis(pt.getExpireAt());
        return DoctorAssistantPendingTaskPayload.builder()
                .pendingTaskId(pt.getId() != null ? pt.getId() : Math.abs(taskId.hashCode()) + 0L)
                .agentSessionId(pt.getAgentSessionId()).toolName(pt.getToolName()).toolDescription(pt.getToolDescription())
                .reason(pt.getReason()).status(pt.getStatus()).reviewComment(pt.getReviewComment())
                .expireAt(expireAt != null ? expireAt : Instant.now().plusSeconds(3600).toEpochMilli()).build();
    }

    public DoctorWorkbenchPayload toDoctorWorkbenchPayload(
            DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, String taskId, String sessionId,
            StructuredTaskResult res, List<PatientVisibleEvidence> visibleEvidence, boolean needsReview,
            DoctorAssistantPendingTaskPayload pendingTask, String execPath, String agentStatus, String fallbackReason) {
        return DoctorWorkbenchPayload.builder()
                .agentSessionId(sessionId).taskId(taskId).conversationId(req.getConversationId()).correlationId(req.getCorrelationId())
                .source(cmd.getSource() == null ? AgentTaskSource.PATIENT_DIALOG_AI_CHAT.name() : cmd.getSource().name())
                .auditTag("PATIENT_DIALOG_AGENT_TASK").reviewStatus(needsReview ? "PENDING_REVIEW" : "AUTO_COMPLETED")
                .executionPath(execPath).agentExecutionStatus(agentStatus).fallbackReason(fallbackReason)
                .taskType(cmd.getTaskType().name()).riskLevel(res.getRiskLevel())
                .needsAttention(res.getNeedsAttention()).needsHumanReview(needsReview)
                .evidenceChainSummary(String.join(" | ", res.getSupportingEvidence()))
                .keyFindings(res.getKeyFindings()).recommendedActions(res.getRecommendedActions()).evidenceSources(res.getEvidenceSources())
                .upstreamEvidenceSources(filterSources(res.getEvidenceSources(), true))
                .agentEvidenceSources(filterSources(res.getEvidenceSources(), false))
                .inferenceEvidence(copyList(res.getInferences(), List.of())).uncertainties(res.getUncertainties())
                .evidenceDetails(toEvidenceDetails(res))
                .patientVisibleEvidence(visibleEvidence == null ? new ArrayList<>() : visibleEvidence.stream().filter(Objects::nonNull)
                        .map(i -> PatientVisibleEvidence.builder().title(i.getTitle()).summary(i.getSummary())
                                .source(i.getSource()).trustLevel(i.getTrustLevel()).build())
                        .collect(Collectors.toCollection(ArrayList::new)))
                .pendingTask(pendingTask).build();
    }

    public WorkbenchPayload toPlatformWorkbenchPayload(
            DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, String taskId, String runId,
            StructuredTaskResult res, boolean needsReview, DoctorAssistantPendingTaskPayload pendingTask,
            String execPath, String agentStatus, String fallbackReason) {
        List<EvidenceDetail> details = toEvidenceDetails(res);
        Map<String, Object> viewData = linkedMap("inferenceEvidence", copyList(res.getInferences(), List.of()),
                "uncertainties", copyList(res.getUncertainties(), List.of()),
                "supportingEvidence", copyList(res.getSupportingEvidence(), List.of()), "evidenceDetails", details);
        Map<String, Object> ext = linkedMap("upstreamEvidenceSources", filterSources(res.getEvidenceSources(), true),
                "agentEvidenceSources", filterSources(res.getEvidenceSources(), false), "evidenceDetails", details);
        return WorkbenchPayload.builder()
                .runId(runId).taskId(taskId).conversationId(req.getConversationId()).correlationId(req.getCorrelationId())
                .source(cmd.getSource() == null ? AgentTaskSource.PATIENT_DIALOG_AI_CHAT.name() : cmd.getSource().name())
                .taskType(cmd.getTaskType().name())
                .viewType(needsReview && pendingTask != null ? WorkbenchViewType.APPROVAL
                        : needsReview ? WorkbenchViewType.REVIEW : WorkbenchViewType.SUMMARY)
                .reviewStatus(needsReview ? "PENDING_REVIEW" : "AUTO_COMPLETED")
                .executionPath(execPath).agentExecutionStatus(agentStatus).fallbackReason(fallbackReason)
                .riskLevel(res.getRiskLevel()).needsAttention(res.getNeedsAttention()).needsHumanReview(needsReview)
                .title(cmd.getTaskType().name()).summary(res.getSummary())
                .evidenceSummary(String.join(" | ", res.getSupportingEvidence()))
                .keyFindings(copyList(res.getKeyFindings(), List.of())).recommendedActions(copyList(res.getRecommendedActions(), List.of()))
                .evidenceSources(copyList(res.getEvidenceSources(), List.of()))
                .availableActions(buildWorkbenchActions(needsReview, pendingTask))
                .pendingTask(pendingTask == null ? null : WorkbenchPendingTask.builder()
                        .approvalTaskId(String.valueOf(pendingTask.getPendingTaskId())).runId(runId).status(pendingTask.getStatus())
                        .title(pendingTask.getToolDescription()).reason(pendingTask.getReason()).expireAt(pendingTask.getExpireAt()).build())
                .viewData(viewData).extensions(ext).build();
    }

    public DoctorAssistantTaskStatus toTaskStatus(AgentResult res, boolean needsReview) {
        if (needsReview) return DoctorAssistantTaskStatus.PENDING_APPROVAL;
        if (res == null || res.getStatus() == null) return DoctorAssistantTaskStatus.ERROR;
        return switch (res.getStatus()) {
            case SUCCESS -> DoctorAssistantTaskStatus.SUCCESS;
            case PENDING_APPROVAL -> DoctorAssistantTaskStatus.PENDING_APPROVAL;
            case ERROR, MAX_STEPS -> DoctorAssistantTaskStatus.ERROR;
        };
    }

    public PlatformTraceContext toTraceContext(
            DoctorAssistantTaskRequest req, AgentExecutionCommand cmd, String runId, String agentId, String toolName) {
        PlatformTraceContext up = req != null ? req.getTraceContext() : null;
        return PlatformTraceContext.builder().traceId(up != null ? up.getTraceId() : null)
                .conversationId(req != null ? req.getConversationId() : null)
                .correlationId(req != null ? req.getCorrelationId() : null)
                .runId(runId).agentId(agentId != null ? agentId : runId).toolName(toolName).build();
    }

    private StructuredTaskResult enrich(StructuredTaskResult base, AgentExecutionCommand cmd) {
        if (base == null) return null;
        List<String> supporting = copyList(base.getSupportingEvidence(), List.of()), sources = copyList(base.getEvidenceSources(), List.of());
        if (cmd != null) {
            if (supporting.size() < 2) supporting = mergeUnique(supporting, buildUpstreamEvidence(cmd));
            sources = mergeUnique(sources, buildUpstreamSources(cmd));
        }
        base.setSupportingEvidence(supporting);
        base.setEvidenceSources(sources);
        if (base.getInferences() == null) base.setInferences(new ArrayList<>());
        List<StructuredEvidenceItem> details = copyDetails(base.getEvidenceDetails(), List.of());
        if (details.isEmpty()) details = synthesize(supporting, sources);
        if (cmd != null) details = mergeDetails(details, synthesize(buildUpstreamEvidence(cmd), buildUpstreamSources(cmd)));
        base.setEvidenceDetails(details);
        return base;
    }

    private List<String> buildUpstreamEvidence(AgentExecutionCommand cmd) {
        List<String> list = new ArrayList<>();
        if (nonEmpty(cmd.getSessionContext())) list.add("上游会话上下文已预加载: " + sumMap(cmd.getSessionContext(), 2));
        if (nonEmpty(cmd.getProfileSnapshot())) list.add("患者画像快照已预加载: " + sumMap(cmd.getProfileSnapshot(), 2));
        if (cmd.getMemorySnapshot() != null) {
            if (nonEmpty(cmd.getMemorySnapshot().getShortTermMemories())) {
                list.add("短期记忆已预加载: " + sumList(cmd.getMemorySnapshot().getShortTermMemories(), 2));
            }
            if (nonEmpty(cmd.getMemorySnapshot().getLongTermMemories())) {
                list.add("长期记忆已预加载: " + sumList(cmd.getMemorySnapshot().getLongTermMemories(), 1));
            }
        }
        if (nonEmpty(cmd.getTriggerDecision())) list.add("上游触发决策已命中: " + sumMap(cmd.getTriggerDecision(), 2));
        return list;
    }

    private List<String> buildUpstreamSources(AgentExecutionCommand cmd) {
        List<String> list = new ArrayList<>();
        if (nonEmpty(cmd.getSessionContext())) list.add("AI_CHAT_SESSION_CONTEXT");
        if (nonEmpty(cmd.getProfileSnapshot())) list.add("PROFILE_SNAPSHOT");
        if (cmd.getMemorySnapshot() != null && (nonEmpty(cmd.getMemorySnapshot().getShortTermMemories())
                || nonEmpty(cmd.getMemorySnapshot().getLongTermMemories()))) list.add("AI_CHAT_MEMORY");
        if (nonEmpty(cmd.getTriggerDecision())) list.add("TRIGGER_DECISION");
        return list;
    }

    private List<StructuredEvidenceItem> synthesize(List<String> evidence, List<String> sources) {
        List<String> evList = copyList(evidence, List.of()), srcList = copyList(sources, List.of());
        List<StructuredEvidenceItem> details = new ArrayList<>();
        for (int i = 0; i < evList.size(); i++) {
            String summary = evList.get(i);
            if (summary == null || summary.isBlank()) continue;
            String src = srcList.isEmpty() ? null : srcList.size() == 1 ? srcList.get(0) : i < srcList.size() ? srcList.get(i) : null;
            boolean up = isUpstream(src);
            details.add(StructuredEvidenceItem.builder().summary(summary).source(src)
                    .evidenceType(up ? "UPSTREAM_CONTEXT" : "SUPPORTING_EVIDENCE").upstream(up).build());
        }
        if (details.isEmpty()) {
            for (String src : srcList) {
                if (src == null || src.isBlank()) continue;
                boolean up = isUpstream(src);
                details.add(StructuredEvidenceItem.builder().summary("证据来源: " + src).source(src)
                        .evidenceType(up ? "UPSTREAM_CONTEXT" : "SOURCE_ONLY").upstream(up).build());
            }
        }
        return details;
    }

    private List<StructuredEvidenceItem> mergeDetails(List<StructuredEvidenceItem> base, List<StructuredEvidenceItem> add) {
        List<StructuredEvidenceItem> merged = copyDetails(base, List.of());
        Set<String> ids = merged.stream().map(this::evId).collect(Collectors.toCollection(LinkedHashSet::new));
        for (StructuredEvidenceItem item : copyDetails(add, List.of())) if (ids.add(evId(item))) merged.add(item);
        return merged;
    }

    private String evId(StructuredEvidenceItem i) {
        return i == null ? "" : String.join("|", def(i.getSummary(), ""), def(i.getSource(), ""), def(i.getEvidenceType(), ""));
    }

    private List<WorkbenchAction> buildWorkbenchActions(boolean needsReview, DoctorAssistantPendingTaskPayload pending) {
        List<WorkbenchAction> actions = new ArrayList<>();
        if (needsReview) {
            actions.add(WorkbenchAction.builder().actionType(WorkbenchActionType.APPROVE).label("审批通过").enabled(pending != null).requiresComment(false).build());
            actions.add(WorkbenchAction.builder().actionType(WorkbenchActionType.REJECT).label("驳回").enabled(pending != null).requiresComment(true).build());
            actions.add(WorkbenchAction.builder().actionType(WorkbenchActionType.REQUEST_INFO).label("补充信息").enabled(true).requiresComment(true).build());
        }
        actions.add(WorkbenchAction.builder().actionType(WorkbenchActionType.RETRY).label("重新执行").enabled(true).requiresComment(false).build());
        return actions;
    }

    private List<EvidenceDetail> toEvidenceDetails(StructuredTaskResult res) {
        return copyDetails(res.getEvidenceDetails(), synthesize(res.getSupportingEvidence(), res.getEvidenceSources())).stream()
                .map(i -> EvidenceDetail.builder().summary(i.getSummary()).source(i.getSource()).evidenceType(i.getEvidenceType())
                        .upstream(i.getUpstream()).title(i.getTitle()).snippet(i.getSnippet()).trustLevel(i.getTrustLevel())
                        .score(i.getScore()).hitReason(i.getHitReason()).build())
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private List<StructuredEvidenceItem> copyDetails(List<StructuredEvidenceItem> primary, List<StructuredEvidenceItem> fb) {
        List<StructuredEvidenceItem> src = primary != null && !primary.isEmpty() ? primary : fb;
        return src == null || src.isEmpty() ? new ArrayList<>() : src.stream().filter(Objects::nonNull)
                .map(i -> StructuredEvidenceItem.builder().summary(i.getSummary()).source(i.getSource())
                        .evidenceType(i.getEvidenceType()).upstream(i.getUpstream()).title(i.getTitle()).snippet(i.getSnippet())
                        .trustLevel(i.getTrustLevel()).score(i.getScore()).hitReason(i.getHitReason()).build())
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private List<String> filterSources(List<String> sources, boolean up) {
        return copyList(sources, List.of()).stream().filter(s -> up == isUpstream(s)).collect(Collectors.toCollection(ArrayList::new));
    }

    private List<String> copyList(List<String> primary, List<String> fb) {
        List<String> src = primary != null && !primary.isEmpty() ? primary : fb;
        return new ArrayList<>(src == null ? List.of() : src);
    }

    private List<String> mergeUnique(List<String> base, List<String> add) {
        Set<String> set = new LinkedHashSet<>(copyList(base, List.of()));
        if (add != null) add.stream().filter(Objects::nonNull).filter(v -> !v.isBlank()).forEach(set::add);
        return new ArrayList<>(set);
    }

    private String sumMap(Map<String, Object> src, int max) {
        return src.entrySet().stream().limit(Math.max(1, max)).map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
    }

    private String sumList(List<?> src, int max) {
        return src.stream().limit(Math.max(1, max)).map(String::valueOf).collect(Collectors.joining(" | "));
    }

    private static boolean isUpstream(String src) { return src != null && UPSTREAM_SOURCES.contains(src); }
    private static boolean nonEmpty(Map<?, ?> m) { return m != null && !m.isEmpty(); }
    private static boolean nonEmpty(List<?> l) { return l != null && !l.isEmpty(); }
    private static String def(String v, String fb) { return v == null || v.isBlank() ? fb : v; }
}
