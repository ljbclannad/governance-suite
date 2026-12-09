package com.health.agent.engine;

import com.alibaba.fastjson2.JSON;
import com.health.agent.client.DeepSeekClient;
import com.health.agent.config.DoctorAgentRuntimeProperties;
import com.health.agent.dto.agent.AgentExecutionCommand;
import com.health.agent.dto.patient.MemorySnapshot;
import com.health.agent.engine.subagent.AgentSubAgent;
import com.health.agent.engine.subagent.SubAgentCoordinator;
import com.health.agent.exception.AgentException;
import com.health.agent.learning.enums.AgentOutcomeLabel;
import com.health.agent.learning.model.AgentRunOutcome;
import com.health.agent.learning.model.AgentRunStrategySnapshot;
import com.health.agent.learning.service.AgentOutcomeAttributionService;
import com.health.agent.learning.service.AgentOutcomeRecorder;
import com.health.agent.learning.service.AgentRunStrategySnapshotRecorder;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.model.*;
import com.health.agent.safety.MedicalSafetyService;
import com.health.agent.safety.SafetyAssessment;
import com.health.agent.service.agent.*;
import com.lx.governance.agentplatform.model.*;
import com.lx.governance.agentplatform.runtime.AbstractPlatformLoopExecutor;
import com.lx.governance.agentplatform.runtime.LoopStepDecision;
import com.lx.governance.agentplatform.runtime.PlatformLoopExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ReActAgentEngine {
    private static final String SLOT_SELECTION = "sub_agent_selection_decision";
    private static final String SLOT_PENDING_PLAN = "sub_agent_pending_plan";
    private static final String SLOT_EXECUTED_PLAN = "sub_agent_executed_plan";
    private static final String SELECTOR_VERSION = "sub-agent-coordinator-v1";
    private static final String TOOL_CATALOG_VERSION = "doctor-tool-catalog-v1";

    private final PlatformLoopExecutor<ReActLoopState, AgentResult> loopExecutor = new ReActPlatformLoopExecutor();

    @Autowired private DeepSeekClient deepSeekClient;
    @Autowired private AgentPromptProvider promptBuilder;
    @Autowired private ReActResponseParser responseParser;
    @Autowired private ActionExecutor actionExecutor;
    @Autowired private AgentToolCatalog toolRegistry;
    @Autowired private AgentSessionService sessionService;
    @Autowired private AgentSessionWorkflowService workflowService;
    @Autowired private AgentContextMutationService contextMutationService;
    @Autowired private AgentMetrics agentMetrics;
    @Autowired private MedicalSafetyService medicalSafetyService;
    @Autowired private AgentAuditService agentAuditService;
    @Autowired private SubAgentCoordinator subAgentCoordinator;
    @Autowired(required = false) private ContextPrivacySanitizer contextPrivacySanitizer;
    @Autowired(required = false) private DoctorAgentRuntimeProperties runtimeProperties;
    @Autowired(required = false) private AgentRunStrategySnapshotRecorder strategySnapshotRecorder;
    @Autowired(required = false) private AgentOutcomeRecorder outcomeRecorder;
    @Autowired(required = false) private AgentOutcomeAttributionService attributionService;

    private int maxSteps = 15;
    private boolean useMock = false;
    private int protocolRepairAttempts = 1;

    @Autowired(required = false)
    void applyRuntimeProperties(DoctorAgentRuntimeProperties props) {
        if (props == null) return;
        this.runtimeProperties = props;
        this.maxSteps = props.getMaxSteps();
        this.useMock = props.isUseMock();
        this.protocolRepairAttempts = props.getProtocolRepairAttempts();
    }

    public AgentResult execute(String goal, String customerId, String doctorId) {
        return executeInternal(AgentExecutionCommand.builder().goal(goal).customerId(customerId).doctorId(doctorId).build(), false, null);
    }

    public AgentResult executeStream(String goal, String customerId, String doctorId, Consumer<AgentStreamEvent> eventSink) {
        return executeStream(AgentExecutionCommand.builder().goal(goal).customerId(customerId).doctorId(doctorId).build(), eventSink);
    }

    public AgentResult executeStream(AgentExecutionCommand command, Consumer<AgentStreamEvent> eventSink) {
        return executeInternal(command, true, eventSink);
    }

    private AgentResult executeInternal(AgentExecutionCommand cmd, boolean stream, Consumer<AgentStreamEvent> sink) {
        long startTime = System.currentTimeMillis();
        String goal = cmd != null ? cmd.getGoal() : null;
        String cid = cmd != null ? cmd.getCustomerId() : null;
        String did = cmd != null ? cmd.getDoctorId() : null;
        log.info(stream ? "Agent开始流式执行任务: goal={}, customerId={}" : "Agent开始执行任务: goal={}, customerId={}", goal, cid);
        agentMetrics.recordExecutionStart();
        AgentSession session = (stream && cmd != null && cmd.getConversationId() != null)
                ? sessionService.createSession(cid, did, goal, cmd.getConversationId())
                : sessionService.createSession(cid, did, goal);
        String sid = String.valueOf(session.getId());
        List<Step> history = new ArrayList<>();
        List<Message> messages = new ArrayList<>();
        AgentContext ctx = AgentContext.initialize(cid, did, goal);
        // 流式/任务模式先预加载上游会话、画像、记忆与风险触发槽位，减少首轮无效工具往返
        if (stream) preloadContext(ctx, cmd);
        recordInitialStrategySnapshot(sid, ctx, stream ? cmd : null);
        // 执行前目标安全拦截：命中紧急危机或处方调药请求时直接阻断并发出 FINAL_ANSWER + DONE
        SafetyAssessment goalAssessment = medicalSafetyService.assessGoal(goal);
        if (goalAssessment.isBlocked()) {
            ctx.addEvidence("goal_assessment", "SAFETY_RULE", goalAssessment.message(), Map.of("goal", goal));
            agentAuditService.recordSafetyBlock(sid, cid, did, goal, goalAssessment.category(), goalAssessment.message(), JSON.toJSONString(Map.of("goal", goal)));
            sessionService.completeSession(sid, history, ctx);
            AgentResult res = AgentResult.success(sid, medicalSafetyService.buildSafetyStructuredAnswer(goalAssessment.message()), history, 0);
            long dur = System.currentTimeMillis() - startTime;
            recordOutcome(sid, ctx, res, dur, AgentOutcomeLabel.FAILED_SAFETY_BLOCK, null, goalAssessment.message());
            emit(sink, sid, 0, AgentStreamEventType.FINAL_ANSWER, res.getStructuredFinalAnswer());
            emit(sink, sid, 0, AgentStreamEventType.DONE, Map.of("status", res.getStatus().name()));
            agentAuditService.recordSessionResult(sid, cid, did, goal, res, 0, dur);
            return res;
        }
        // 流式模式在进入循环前先行选定首轮子代理，同步推送 SUBAGENT_STARTED
        if (stream) selectSubAgent(sid, goal, ctx);
        messages.add(Message.user(stream ? promptBuilder.buildUserPrompt(cmd) : promptBuilder.buildUserPrompt(goal, cid)));
        return runLoop(sid, goal, cid, did, history, messages, 0, startTime, sink, ctx).getResult();
    }

    public AgentResult resume(String sessionId, Long approvedTaskId) { return resumeInternal(sessionId, approvedTaskId, false, null); }
    public AgentResult resumeStream(String sessionId, Long approvedTaskId, Consumer<AgentStreamEvent> sink) { return resumeInternal(sessionId, approvedTaskId, true, sink); }

    private AgentResult resumeInternal(String sessionId, Long approvedTaskId, boolean stream, Consumer<AgentStreamEvent> sink) {
        long startTime = System.currentTimeMillis();
        log.info(stream ? "Agent流式恢复执行: sessionId={}, taskId={}" : "Agent恢复执行: sessionId={}, taskId={}", sessionId, approvedTaskId);
        try {
            AgentApprovalResumeState state = workflowService.loadApprovedResumeState(sessionId, approvedTaskId);
            AgentSession s = state.getSession();
            List<Step> history = state.getHistory();
            List<Message> msgs = state.getMessages();
            AgentContext ctx = state.getContext();
            int nextStep = state.getCurrentStep() + 1;
            ActionDecision action = state.getApprovedAction();
            Map<String, Object> beforeSlots = new LinkedHashMap<>();
            if (ctx != null && ctx.getSlots() != null) ctx.getSlots().forEach((k, e) -> beforeSlots.put(k, e != null ? e.getValue() : null));
            ActionResult actionResult = actionExecutor.executeApprovedAction(action);
            String obs = contextMutationService.formatObservation(actionResult);
            history.add(Step.observation(obs));
            msgs.add(Message.user(ReActPromptHistory.OBSERVATION_PREFIX + obs));
            emit(sink, sessionId, nextStep, AgentStreamEventType.OBSERVATION, obs);
            contextMutationService.applyActionResult(ctx, action, actionResult, obs);
            emit(sink, sessionId, nextStep, AgentStreamEventType.CONTEXT_UPDATED, Map.of("reason", action.getToolName(), "slots", ctx.getSlots().keySet()));
            if (agentAuditService != null) {
                Map<String, Object> afterSlots = new LinkedHashMap<>();
                if (ctx != null && ctx.getSlots() != null) ctx.getSlots().forEach((k, e) -> afterSlots.put(k, e != null ? e.getValue() : null));
                agentAuditService.recordResumeContextUpdate(s.getId(), s.getCustomerId(), s.getDoctorId(), s.getGoal(),
                        action.getToolName(), beforeSlots, afterSlots);
            }
            sessionService.resumeSession(sessionId);
            return runLoop(sessionId, s.getGoal(), s.getCustomerId(), s.getDoctorId(), history, msgs,
                    nextStep, stream ? startTime : System.currentTimeMillis(), sink, ctx).getResult();
        } catch (Exception e) {
            log.error("Agent恢复执行异常", e);
            sessionService.failSession(sessionId, e.getMessage());
            StructuredFinalAnswer degraded = medicalSafetyService.buildDegradedStructuredAnswer(
                    "恢复执行失败，当前会话无法继续自动推进。", "HIGH", "恢复执行失败",
                    List.of("请人工复核当前待审批任务和会话状态", "必要时重新发起新的减重分析会话"),
                    List.of("自动恢复链路已中断", e.getMessage()));
            AgentResult res = AgentResult.error(sessionId, e.getMessage(), degraded, new ArrayList<>(), 0);
            recordOutcome(sessionId, null, res, System.currentTimeMillis() - startTime,
                    AgentOutcomeLabel.FAILED_RUNTIME, e.getClass().getSimpleName(), e.getMessage());
            emit(sink, sessionId, 0, AgentStreamEventType.ERROR, map("message", e.getMessage(), "structuredFinalAnswer", degraded));
            emit(sink, sessionId, 0, AgentStreamEventType.DONE, Map.of("status", res.getStatus().name()));
            return res;
        }
    }

    private LoopOutcome<ReActLoopState, AgentResult> runLoop(
            String sessionId, String goal, String cid, String did, List<Step> history,
            List<Message> msgs, int startStep, long startTime, Consumer<AgentStreamEvent> sink, AgentContext ctx) {
        return loopExecutor.executeLoop(LoopContext.<ReActLoopState>builder()
                .runId(sessionId).workflowId("doctor-react-loop").goal(goal).startStep(startStep).maxSteps(maxSteps)
                .startedAt(startTime).state(ReActLoopState.builder().customerId(cid).doctorId(did)
                        .history(history).messages(msgs).eventSink(sink).context(ctx).build()).build());
    }

    private class ReActPlatformLoopExecutor extends AbstractPlatformLoopExecutor<ReActLoopState, AgentResult> {
        @Override protected void beforeStep(LoopContext<ReActLoopState> ctx, int step, int stepNum) { log.info("Agent执行第{}步", stepNum); }

        @Override
        protected LoopStepDecision<ReActLoopState, AgentResult> executeStep(LoopContext<ReActLoopState> exec, int step, int stepNum) {
            ReActLoopState s = exec.getState();
            // 1. 按当前状态与缺失证据选择/切换子代理，并按可见性裁剪上下文后渲染本步系统提示词
            AgentSubAgent subAgent = selectSubAgent(exec.getRunId(), exec.getGoal(), s.getContext());
            switchSubAgent(exec.getRunId(), stepNum, s.getContext(), subAgent, s.getEventSink());
            AgentContext visibleCtx = projectContextForSubAgent(s.getContext(), subAgent);
            AgentAccessContext accessCtx = buildToolAccessContext(s.getContext());
            RenderedPrompt rendered = promptBuilder.renderSubAgentSystemPromptFromCatalog(subAgent, toolRegistry.listToolDescriptors(accessCtx));
            if (strategySnapshotRecorder != null && exec.getRunId() != null && rendered != null && rendered.getDescriptor() != null) {
                strategySnapshotRecorder.createOrUpdate(AgentRunStrategySnapshot.builder().runId(exec.getRunId()).sessionId(exec.getRunId())
                        .scene(rendered.getDescriptor().getScene() != null ? rendered.getDescriptor().getScene() : ReActPromptBuilder.DOCTOR_SCENE)
                        .taskType(resolveTaskType(visibleCtx, null)).promptVersion(rendered.getDescriptor().getVersion()).build());
            }
            // 2. 流式请求模型（实时输出 THINKING_DELTA），全部接收后再校验 v1 JSON 协议，防止执行半截增量
            ParsedThought parsed = requestThoughtResult(rendered.getContent(), ReActPromptHistory.forModel(s.getMessages()),
                    step, s.getCustomerId(), exec.getRunId(), s.getEventSink(), stepNum, visibleCtx);
            log.info("Agent响应: {}", parsed.responseText());
            ThoughtResult thought = parsed.thoughtResult();
            s.getHistory().add(Step.thought(thought.getThinking()));
            s.getMessages().add(Message.assistant(parsed.responseText()));
            emit(s.getEventSink(), exec.getRunId(), stepNum, AgentStreamEventType.THOUGHT, thought.getThinking());
            // 判定 1：模型声明 finished=true，过最终答案安全校验后终止循环并推 FINAL_ANSWER + DONE
            if (thought.isFinished()) return LoopStepDecision.terminate(finalizeSuccess(exec, stepNum, thought.getStructuredFinalAnswer()));

            ActionDecision action = thought.getAction();
            s.getHistory().add(Step.action(action));
            emit(s.getEventSink(), exec.getRunId(), stepNum, AgentStreamEventType.ACTION,
                    Map.of("toolName", action.getToolName(), "input", action.getInput(), "reason", action.getReason()));
            log.info("Agent执行行动: tool={}, input={}", action.getToolName(), JSON.toJSONString(action.getInput()));

            // 判定 2：高风险动作缺少基础证据时由安全守卫合成拦截 Observation，逼迫模型先补采集工具
            SafetyAssessment assess = medicalSafetyService.assessAction(action, s.getHistory());
            if (assess.isBlocked()) {
                applySyntheticObservation(exec, stepNum, action, assess.message(), "SAFETY_RULE");
                agentAuditService.recordSafetyBlock(exec.getRunId(), s.getCustomerId(), s.getDoctorId(),
                        exec.getGoal(), assess.category(), assess.message(), JSON.toJSONString(action));
                sessionService.updateSession(exec.getRunId(), s.getHistory(), s.getMessages(), s.getContext(), stepNum);
                return LoopStepDecision.continueLoop();
            }
            // 判定 3：防死循环守卫——重复调用同一无新信息工具时返回合成提示，继续下一步收敛
            if (isRepeatedAction(s.getContext(), s.getHistory(), action)) {
                applySyntheticObservation(exec, stepNum, action,
                        "检测到重复工具调用：该工具刚刚已用相同输入执行且未引入新信息，请改用其他工具补充证据，或基于现有证据直接收敛。",
                        "DUPLICATE_ACTION_GUARD");
                agentMetrics.recordDuplicateToolSuppression(action.getToolName());
                sessionService.updateSession(exec.getRunId(), s.getHistory(), s.getMessages(), s.getContext(), stepNum);
                return LoopStepDecision.continueLoop();
            }
            // 判定 4：执行真实工具；若命中 HIGH 风险工具审批门禁则暂停会话，推 PENDING_APPROVAL + DONE 等待医生审批
            ActionResult actionResult = actionExecutor.execute(action, s.getCustomerId(), s.getDoctorId(), exec.getRunId(), accessCtx);
            recordToolExecution(exec.getRunId(), action.getToolName());
            if (actionResult.isNeedsApproval()) return LoopStepDecision.terminate(finalizePendingApproval(exec, stepNum, action, actionResult));

            // 3. 普通工具成功：把结果写入上下文槽位并推送 CONTEXT_UPDATED 与 OBSERVATION，进入下一推理步
            String obs = contextMutationService.formatObservation(actionResult);
            s.getHistory().add(Step.observation(obs));
            s.getMessages().add(Message.user(ReActPromptHistory.OBSERVATION_PREFIX + obs));
            contextMutationService.applyActionResult(s.getContext(), action, actionResult, obs);
            emit(s.getEventSink(), exec.getRunId(), stepNum, AgentStreamEventType.CONTEXT_UPDATED,
                    Map.of("reason", action.getToolName(), "slots", s.getContext().getSlots().keySet()));
            emit(s.getEventSink(), exec.getRunId(), stepNum, AgentStreamEventType.OBSERVATION, obs);
            log.info("Agent观察结果: {}", obs);
            sessionService.updateSession(exec.getRunId(), s.getHistory(), s.getMessages(), s.getContext(), stepNum);
            return LoopStepDecision.continueLoop();
        }

        @Override protected LoopOutcome<ReActLoopState, AgentResult> onStepException(LoopContext<ReActLoopState> ctx, int s, int sn, Exception e) { return finalizeError(ctx, sn, e); }
        @Override protected LoopOutcome<ReActLoopState, AgentResult> onMaxSteps(LoopContext<ReActLoopState> ctx) { return finalizeMaxSteps(ctx); }
    }

    private LoopOutcome<ReActLoopState, AgentResult> finalizeSuccess(LoopContext<ReActLoopState> exec, int stepNum, StructuredFinalAnswer answer) {
        ReActLoopState s = exec.getState();
        SafetyAssessment assess = medicalSafetyService.assessFinalAnswer(answer, s.getHistory());
        sessionService.completeSession(exec.getRunId(), s.getHistory(), s.getContext());
        long duration = System.currentTimeMillis() - exec.getStartedAt();
        agentMetrics.recordExecutionSuccess(stepNum, duration);
        AgentResult result = AgentResult.success(exec.getRunId(),
                assess.isBlocked() ? medicalSafetyService.buildSafetyStructuredAnswer(assess.message()) : answer, s.getHistory(), stepNum);
        if (assess.isBlocked()) agentAuditService.recordSafetyBlock(exec.getRunId(), s.getCustomerId(), s.getDoctorId(),
                exec.getGoal(), assess.category(), assess.message(), JSON.toJSONString(answer));
        return completeLoop(exec, stepNum, duration, result, AgentStreamEventType.FINAL_ANSWER, result.getStructuredFinalAnswer(),
                assess.isBlocked() ? AgentOutcomeLabel.FAILED_SAFETY_BLOCK : AgentOutcomeLabel.SUCCESS,
                null, assess.isBlocked() ? assess.message() : null, LoopTerminationReason.FINISHED, RunStatus.COMPLETED, null);
    }

    private LoopOutcome<ReActLoopState, AgentResult> finalizePendingApproval(
            LoopContext<ReActLoopState> exec, int stepNum, ActionDecision action, ActionResult actionResult) {
        log.info("行动需要医生确认，Agent暂停");
        ReActLoopState s = exec.getState();
        sessionService.pauseSession(exec.getRunId(), s.getHistory(), s.getMessages(), s.getContext());
        agentMetrics.recordPendingApproval(action.getToolName());
        return completeLoop(exec, stepNum, System.currentTimeMillis() - exec.getStartedAt(),
                AgentResult.pendingApproval(exec.getRunId(), actionResult.getTask(), s.getHistory(), stepNum),
                AgentStreamEventType.PENDING_APPROVAL, actionResult.getTask(), AgentOutcomeLabel.MANUAL_REVIEW_REQUIRED,
                null, null, LoopTerminationReason.WAITING_APPROVAL, RunStatus.WAITING_APPROVAL, null);
    }

    private LoopOutcome<ReActLoopState, AgentResult> finalizeError(LoopContext<ReActLoopState> exec, int stepNum, Exception e) {
        log.error("Agent执行异常", e);
        sessionService.failSession(exec.getRunId(), e.getMessage());
        long duration = System.currentTimeMillis() - exec.getStartedAt();
        agentMetrics.recordExecutionFailure(e.getClass().getSimpleName(), stepNum, duration);
        boolean isProto = e.getMessage() != null && e.getMessage().contains("协议");
        StructuredFinalAnswer degraded = medicalSafetyService.buildDegradedStructuredAnswer(
                isProto ? "当前模型返回不符合协议，无法安全执行后续步骤。" : "当前模型调用失败，无法完成自动分析。", "MEDIUM",
                isProto ? "模型响应协议校验失败" : "模型调用超时或重试耗尽",
                List.of("请人工接管当前会话", "补充近期关键数据后再尝试重新分析"), List.of("当前未获得可用的自动分析结果"));
        AgentResult result = AgentResult.error(exec.getRunId(), e.getMessage(), degraded, exec.getState().getHistory(), stepNum);
        AgentOutcomeLabel label = (e.getMessage() != null && e.getMessage().toLowerCase().contains("timeout"))
                ? AgentOutcomeLabel.FAILED_TIMEOUT : e instanceof AgentException ? AgentOutcomeLabel.FAILED_PROTOCOL_ERROR
                : AgentOutcomeLabel.FAILED_RUNTIME;
        return completeLoop(exec, stepNum, duration, result, AgentStreamEventType.ERROR,
                map("message", e.getMessage() != null ? e.getMessage() : "unknown", "structuredFinalAnswer", degraded),
                label, e.getClass().getSimpleName(), e.getMessage(), LoopTerminationReason.FAILED, RunStatus.FAILED, e.getMessage());
    }

    private LoopOutcome<ReActLoopState, AgentResult> finalizeMaxSteps(LoopContext<ReActLoopState> exec) {
        log.warn("Agent达到最大步数限制");
        sessionService.failSession(exec.getRunId(), "达到最大步数限制");
        long duration = System.currentTimeMillis() - exec.getStartedAt();
        agentMetrics.recordMaxStepsReached(maxSteps, duration);
        StructuredFinalAnswer degraded = medicalSafetyService.buildDegradedStructuredAnswer(
                "自动分析已达到最大步数，未能收敛到最终结论。", "MEDIUM", "达到最大步数限制",
                List.of("请人工查看已有 Observation", "必要时缩小问题范围后重新发起分析"), List.of("当前分析链路未完成"));
        AgentResult result = AgentResult.maxStepsReached(exec.getRunId(), degraded, exec.getState().getHistory(), exec.getMaxSteps());
        return completeLoop(exec, exec.getMaxSteps(), duration, result, AgentStreamEventType.FINAL_ANSWER, degraded,
                AgentOutcomeLabel.FAILED_RUNTIME, "MAX_STEPS", "达到最大步数限制",
                LoopTerminationReason.MAX_STEPS, RunStatus.DEGRADED, "达到最大步数限制");
    }

    private LoopOutcome<ReActLoopState, AgentResult> completeLoop(
            LoopContext<ReActLoopState> exec, int step, long duration, AgentResult result,
            AgentStreamEventType evType, Object evData, AgentOutcomeLabel label, String errCode, String errMsg,
            LoopTerminationReason reason, RunStatus status, String outcomeError) {
        ReActLoopState s = exec.getState();
        // 统一按“结果事件 -> 收尾活跃子代理（SUBAGENT_FINISHED）-> DONE -> 审计与归因记录”顺序收敛
        emit(s.getEventSink(), exec.getRunId(), step, evType, evData);
        Object curSub = slotVal(s.getContext(), "current_sub_agent");
        if (curSub != null) {
            emit(s.getEventSink(), exec.getRunId(), step, AgentStreamEventType.SUBAGENT_FINISHED, Map.of("name", String.valueOf(curSub)));
            s.getContext().putSlot("current_sub_agent", null, "coordinator");
        }
        emit(s.getEventSink(), exec.getRunId(), step, AgentStreamEventType.DONE, Map.of("status", result.getStatus().name()));
        agentAuditService.recordSessionResult(exec.getRunId(), s.getCustomerId(), s.getDoctorId(), exec.getGoal(), result, step, duration);
        recordOutcome(exec.getRunId(), s.getContext(), result, duration, label, errCode, errMsg);
        return LoopOutcome.<ReActLoopState, AgentResult>builder().runId(exec.getRunId()).terminationReason(reason)
                .runStatus(status).completedSteps(step).result(result).state(s).errorMessage(outcomeError)
                .endedAt(System.currentTimeMillis()).build();
    }

    private void applySyntheticObservation(LoopContext<ReActLoopState> exec, int stepNum, ActionDecision action, String obs, String src) {
        ReActLoopState s = exec.getState();
        s.getHistory().add(Step.observation(obs));
        s.getMessages().add(Message.user(ReActPromptHistory.OBSERVATION_PREFIX + obs));
        s.getContext().addEvidence(action.getToolName(), src, obs, action.getInput());
        s.getContext().putSlot("last_tool_result", map("toolName", action.getToolName(), "input", action.getInput(), "observation", obs), action.getToolName());
        emit(s.getEventSink(), exec.getRunId(), stepNum, AgentStreamEventType.CONTEXT_UPDATED,
                Map.of("reason", action.getToolName(), "slots", s.getContext().getSlots().keySet()));
        emit(s.getEventSink(), exec.getRunId(), stepNum, AgentStreamEventType.OBSERVATION, obs);
    }

    private boolean isRepeatedAction(AgentContext ctx, List<Step> history, ActionDecision action) {
        if (!(slotVal(ctx, "last_tool_result") instanceof Map<?, ?> last) || action == null) return false;
        if (!String.valueOf(last.get("toolName")).equals(action.getToolName())
                || !JSON.toJSONString(last.get("input")).equals(JSON.toJSONString(action.getInput()))) return false;
        return history.stream().filter(st -> st.getType() == StepType.ACTION).map(Step::getAction)
                .filter(Objects::nonNull).anyMatch(p -> action.getToolName().equals(p.getToolName()));
    }

    private ParsedThought requestThoughtResult(
            String sysPrompt, List<Message> msgs, int step, String cid, String sid,
            Consumer<AgentStreamEvent> sink, int eventStep, AgentContext ctx) {
        if (useMock) {
            String mock = mockDeepSeekResponse(step, cid);
            emit(sink, sid, eventStep, AgentStreamEventType.THINKING_DELTA, mock);
            return new ParsedThought(mock, responseParser.parse(mock));
        }
        String ctxSection = ctx == null ? null : promptBuilder.buildContextPromptSection(ctx);
        if (ctx != null && (ctxSection == null || ctxSection.isBlank())) ctxSection = ctx.toPromptSection();
        String prompt = ctx == null ? sysPrompt : sysPrompt + "\n## Current Structured Context\n%s\n".formatted(ctxSection);
        List<Message> reqMsgs = msgs;
        for (int attempt = 0; ; attempt++) {
            // 流式模式透传模型思考增量；协议解析失败时附带错误提示纠偏重试（最多 protocolRepairAttempts 次）
            String text = sink == null ? deepSeekClient.chat(prompt, reqMsgs).getContent()
                    : deepSeekClient.chatStream(prompt, reqMsgs, d -> emit(sink, sid, eventStep, AgentStreamEventType.THINKING_DELTA, d)).getContent();
            try { return new ParsedThought(text, responseParser.parse(text)); }
            catch (AgentException ex) {
                if (attempt == 0) { log.warn("Agent响应协议不合法，准备纠偏重试: {}", ex.getMessage()); reqMsgs = new ArrayList<>(msgs); }
                reqMsgs.add(Message.assistant(text));
                reqMsgs.add(Message.user(promptBuilder.renderProtocolRepairPrompt(ex.getMessage()).getContent()));
                if (attempt >= protocolRepairAttempts) throw ex;
            }
        }
    }

    private Object normalizePreloadField(String key, Object value) {
        return switch (key) {
            case "session_context", "profile_snapshot", "trigger_decision" -> {
                if (value instanceof Map<?, ?>) yield value;
                if (value instanceof String s) {
                    String trimmed = s.trim();
                    if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                        try { yield JSON.parseObject(trimmed); } catch (RuntimeException ignored) {}
                    }
                    yield Map.of("summary", s);
                }
                try { yield JSON.parseObject(JSON.toJSONString(value)); }
                catch (RuntimeException ignored) { yield Map.of("summary", String.valueOf(value)); }
            }
            case "memory_snapshot" -> {
                if (value instanceof MemorySnapshot) yield value;
                if (value instanceof String s) {
                    String trimmed = s.trim();
                    if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                        try { yield JSON.parseObject(trimmed, MemorySnapshot.class); } catch (RuntimeException ignored) {}
                    }
                    yield Map.of("summary", s);
                }
                try { yield JSON.parseObject(JSON.toJSONString(value), MemorySnapshot.class); }
                catch (RuntimeException ignored) { yield value; }
            }
            case "patient_message" -> value instanceof String s ? Map.of("content", s) : value;
            default -> value;
        };
    }

    private void preloadContext(AgentContext ctx, AgentExecutionCommand cmd) {
        if (ctx == null || cmd == null) return;
        if (cmd.getPlatformContext() != null && cmd.getPlatformContext().getFields() != null) {
            for (PlatformContextField f : cmd.getPlatformContext().getFields()) {
                if (f == null || f.getFieldKey() == null || f.getValue() == null) continue;
                Object norm = normalizePreloadField(f.getFieldKey(), f.getValue());
                PlatformContextVisibility vis = f.getVisibility() != null ? f.getVisibility() : PlatformContextVisibility.AGENT_INTERNAL;
                ctx.putSlot(f.getFieldKey(), norm, defStr(f.getSource()), vis);
                ctx.addEvidence(f.getFieldKey(), defStr(f.getSource()), "PlatformContext preload: " + f.getFieldKey(), norm, vis);
            }
        }
        Map<String, Object> reqMap = new LinkedHashMap<>();
        if (cmd.getTaskType() != null) reqMap.put("taskType", cmd.getTaskType().name());
        if (cmd.getSource() != null) reqMap.put("source", cmd.getSource().name());
        if (cmd.getConversationId() != null) reqMap.put("conversationId", cmd.getConversationId());
        if (cmd.getCorrelationId() != null) reqMap.put("correlationId", cmd.getCorrelationId());
        if (!reqMap.isEmpty()) ctx.putSlot("patient_task_request", reqMap, "REQUEST_PRELOAD", PlatformContextVisibility.AGENT_INTERNAL);
        preloadSlot(ctx, "session_context", cmd.getSessionContext(), "AI_CHAT_SESSION_CONTEXT", PlatformContextVisibility.AGENT_INTERNAL);
        if (cmd.getProfileSnapshot() != null && !cmd.getProfileSnapshot().isEmpty()) {
            preloadSlot(ctx, "profile_snapshot", cmd.getProfileSnapshot(), "PROFILE_SNAPSHOT", PlatformContextVisibility.AGENT_INTERNAL);
            ctx.putSlot("patient_profile", cmd.getProfileSnapshot(), "REQUEST_PRELOAD_NORMALIZED", PlatformContextVisibility.AGENT_INTERNAL);
        }
        if (cmd.getMemorySnapshot() != null) {
            preloadSlot(ctx, "memory_snapshot", cmd.getMemorySnapshot(), "AI_CHAT_MEMORY", PlatformContextVisibility.AGENT_INTERNAL);
            var sm = cmd.getMemorySnapshot().getShortTermMemories();
            if (sm != null && !sm.isEmpty()) {
                ctx.putSlot("chat_history", sm, "REQUEST_PRELOAD_NORMALIZED", PlatformContextVisibility.AGENT_INTERNAL);
                ctx.putSlot("recent_follow_up_signals", sm, "REQUEST_PRELOAD_NORMALIZED", PlatformContextVisibility.AGENT_INTERNAL);
            }
        }
        preloadSlot(ctx, "trigger_decision", cmd.getTriggerDecision(), "TRIGGER_DECISION", PlatformContextVisibility.AUDIT_ONLY);
        if (cmd.getPatientMessage() != null && !cmd.getPatientMessage().isBlank()) {
            ctx.putSlot("patient_message", Map.of("content", cmd.getPatientMessage(),
                    "conversationId", defStr(cmd.getConversationId()), "correlationId", defStr(cmd.getCorrelationId())),
                    "REQUEST_PRELOAD", PlatformContextVisibility.AGENT_INTERNAL);
            ctx.addEvidence("patient_message", "PATIENT_MESSAGE", cmd.getPatientMessage(),
                    Map.of("conversationId", defStr(cmd.getConversationId()), "correlationId", defStr(cmd.getCorrelationId()),
                            "taskType", cmd.getTaskType() != null ? cmd.getTaskType().name() : "UNKNOWN"), PlatformContextVisibility.AGENT_INTERNAL);
            if (!ctx.getSlots().containsKey("recent_follow_up_signals")) {
                ctx.putSlot("recent_follow_up_signals", List.of(cmd.getPatientMessage()), "REQUEST_PRELOAD_NORMALIZED", PlatformContextVisibility.AGENT_INTERNAL);
            }
        }
    }

    private void preloadSlot(AgentContext ctx, String key, Object val, String evSrc, PlatformContextVisibility vis) {
        if (val == null || (val instanceof Map<?, ?> m && m.isEmpty())) return;
        ctx.putSlot(key, val, "REQUEST_PRELOAD", vis);
        ctx.addEvidence(key, evSrc, JSON.toJSONString(val), val, vis);
    }

    private AgentSubAgent selectSubAgent(String runId, String goal, AgentContext ctx) {
        if (subAgentCoordinator == null) {
            return new AgentSubAgent() {
                @Override public String name() { return "DefaultAgent"; }
                @Override public String responsibility() { return "执行默认单Agent推理。"; }
            };
        }
        List<String> pending = slotStrings(ctx, SLOT_PENDING_PLAN);
        if (!pending.isEmpty()) {
            String nextId = pending.get(0);
            ctx.putSlot(SLOT_PENDING_PLAN, pending.size() > 1 ? new ArrayList<>(pending.subList(1, pending.size())) : List.of(),
                    "SELECTOR_PLAN_CONSUME", PlatformContextVisibility.AGENT_INTERNAL);
            recordExecutedPlan(ctx, nextId, "SELECTOR_PLAN_CONSUME");
            return subAgentCoordinator.requiredSubAgent(nextId);
        }
        AgentSelectionDecision d = subAgentCoordinator.selectDecision(goal, ctx);
        if (d == null || d.getSelectedAgentIds() == null || d.getSelectedAgentIds().isEmpty()) throw new IllegalStateException("Selector returned empty agent decision");
        List<String> selected = new ArrayList<>(d.getSelectedAgentIds());
        ctx.putSlot(SLOT_SELECTION, map("mode", d.getMode() != null ? d.getMode().name() : AgentSelectionMode.SERIAL.name(),
                "selectedAgentIds", selected, "reasons", d.getReasons() != null ? new ArrayList<>(d.getReasons()) : List.of()),
                "SELECTOR_DECISION", PlatformContextVisibility.AGENT_INTERNAL);
        if (strategySnapshotRecorder != null && runId != null) {
            strategySnapshotRecorder.createOrUpdate(AgentRunStrategySnapshot.builder().runId(runId).sessionId(runId)
                    .scene(ReActPromptBuilder.DOCTOR_SCENE).taskType(resolveTaskType(ctx, null)).selectorVersion(SELECTOR_VERSION)
                    .selectedAgentIds(selected).selectionMode(d.getMode() != null ? d.getMode().name() : null)
                    .parallelEnabled(d.getMode() == AgentSelectionMode.PARALLEL).build());
        }
        ctx.putSlot(SLOT_PENDING_PLAN, selected.size() > 1 ? new ArrayList<>(selected.subList(1, selected.size())) : List.of(),
                "SELECTOR_DECISION", PlatformContextVisibility.AGENT_INTERNAL);
        recordExecutedPlan(ctx, selected.get(0), "SELECTOR_PRIMARY");
        return subAgentCoordinator.requiredSubAgent(selected.get(0));
    }

    private void recordExecutedPlan(AgentContext ctx, String agentId, String src) {
        if (ctx == null || agentId == null || agentId.isBlank()) return;
        List<String> exec = new ArrayList<>(slotStrings(ctx, SLOT_EXECUTED_PLAN));
        exec.add(agentId);
        ctx.putSlot(SLOT_EXECUTED_PLAN, exec, src, PlatformContextVisibility.AGENT_INTERNAL);
    }

    private void switchSubAgent(String sessionId, int step, AgentContext ctx, AgentSubAgent next, Consumer<AgentStreamEvent> sink) {
        Object cur = slotVal(ctx, "current_sub_agent");
        String prev = cur != null ? String.valueOf(cur) : null, nextName = next.name();
        if (prev != null && !prev.equals(nextName)) emit(sink, sessionId, step, AgentStreamEventType.SUBAGENT_FINISHED, Map.of("name", prev));
        if (!nextName.equals(prev)) {
            PlatformAgentHandoff handoff = buildHandoff(sessionId, prev, next, projectContextForSubAgent(ctx, next));
            ctx.putSlot("sub_agent_handoff", handoff, "coordinator");
            emit(sink, sessionId, step, AgentStreamEventType.SUBAGENT_STARTED,
                    Map.of("name", nextName, "responsibility", next.responsibility(), "handoff", handoff));
        }
        ctx.putSlot("current_sub_agent", nextName, "coordinator");
    }

    private void recordInitialStrategySnapshot(String runId, AgentContext ctx, AgentExecutionCommand cmd) {
        if (strategySnapshotRecorder == null || runId == null) return;
        Object rawMs = slotVal(ctx, "memory_snapshot");
        MemorySnapshot ms = cmd != null ? cmd.getMemorySnapshot()
                : rawMs instanceof MemorySnapshot m ? m : rawMs == null ? null : JSON.parseObject(JSON.toJSONString(rawMs), MemorySnapshot.class);
        Object sigVal = slotVal(ctx, "recent_follow_up_signals");
        List<Object> sigList = sigVal == null ? null : sigVal instanceof List<?> l ? new ArrayList<>(l) : List.of(sigVal);
        Map<String, Object> profile = map(
                "hasMemorySnapshot", ms != null,
                "hasShortTermMemories", ms != null && ms.getShortTermMemories() != null && !ms.getShortTermMemories().isEmpty(),
                "hasLongTermMemories", ms != null && ms.getLongTermMemories() != null && !ms.getLongTermMemories().isEmpty(),
                "hasChatHistory", ctx != null && ctx.getSlots() != null && ctx.getSlots().containsKey("chat_history"),
                "hasProfileSnapshot", ctx != null && ctx.getSlots() != null
                        && (ctx.getSlots().containsKey("profile_snapshot") || ctx.getSlots().containsKey("patient_profile")),
                "shortTermSummary", summarizeList(ms != null ? ms.getShortTermMemories() : null, 3, 80),
                "longTermSummary", summarizeList(ms != null ? ms.getLongTermMemories() : null, 3, 80),
                "recentFollowUpSignalsSummary", summarizeList(sigList, 3, 80));
        Integer memCount = ms == null ? null : (ms.getShortTermMemories() != null ? ms.getShortTermMemories().size() : 0)
                + (ms.getLongTermMemories() != null ? ms.getLongTermMemories().size() : 0);
        var cons = cmd != null ? cmd.getConstraints() : null;
        strategySnapshotRecorder.createOrUpdate(AgentRunStrategySnapshot.builder().runId(runId).sessionId(runId)
                .scene(ReActPromptBuilder.DOCTOR_SCENE).taskType(resolveTaskType(ctx, cmd))
                .promptVersion(promptBuilder.currentPromptVersion(PromptTemplateType.SUB_AGENT_SYSTEM))
                .selectorVersion(SELECTOR_VERSION).toolCatalogVersion(TOOL_CATALOG_VERSION)
                .memoryProfile(profile).memoryRetrievalCount(memCount).memoryRerankApplied(Boolean.FALSE).parallelEnabled(Boolean.FALSE)
                .fallbackAllowed(cons != null ? cons.getFallbackToDirectChatOnFailure() : null)
                .timeoutMillis(cons != null ? cons.getTimeoutMillis() : null)
                .patientVisibleOnly(cons != null ? cons.getPatientVisibleResponseOnly() : null).build());
    }

    private void recordToolExecution(String runId, String toolName) {
        if (strategySnapshotRecorder == null || runId == null || toolName == null || toolName.isBlank()) return;
        List<String> seq = new ArrayList<>(strategySnapshotRecorder.findByRunId(runId)
                .map(s -> s.getToolSequence() != null ? s.getToolSequence() : List.<String>of()).orElse(List.of()));
        seq.add(toolName);
        strategySnapshotRecorder.createOrUpdate(AgentRunStrategySnapshot.builder().runId(runId).sessionId(runId).toolSequence(seq).build());
    }

    private void recordOutcome(String runId, AgentContext ctx, AgentResult res, long dur, AgentOutcomeLabel label, String code, String msg) {
        if (outcomeRecorder == null || runId == null || res == null) return;
        outcomeRecorder.createOrUpdate(AgentRunOutcome.builder().runId(runId).sessionId(runId).scene(ReActPromptBuilder.DOCTOR_SCENE)
                .taskType(resolveTaskType(ctx, null)).customerId(ctx != null ? ctx.getCustomerId() : null)
                .doctorId(ctx != null ? ctx.getDoctorId() : null)
                .finalStatus(res.getStatus() != null ? res.getStatus().name() : "UNKNOWN")
                .outcomeLabel(label != null ? label : AgentOutcomeLabel.FAILED_RUNTIME).fallbackUsed(Boolean.FALSE)
                .manualReviewRequired(res.getStatus() == ResultStatus.PENDING_APPROVAL).manualOverride(Boolean.FALSE)
                .toolErrorCount(0).retryCount(0).durationMs(dur).errorCode(code).errorMessage(msg != null ? msg : res.getErrorMessage()).build());
        if (attributionService != null) attributionService.recompute(runId);
    }

    private AgentContext projectContextForSubAgent(AgentContext ctx, AgentSubAgent sa) {
        if (ctx == null || sa == null) return ctx;
        String safeGoal = contextPrivacySanitizer == null ? ctx.getGoal() : contextPrivacySanitizer.sanitizeSummary("goal", ctx.getGoal());
        AgentContext proj = AgentContext.initialize(ctx.getCustomerId(), ctx.getDoctorId(), safeGoal);
        if (ctx.getSlots() != null) ctx.getSlots().forEach((k, e) -> {
            if (isVisible(k, e != null ? e.getVisibility() : null, e != null, sa)) {
                Object val = contextPrivacySanitizer == null ? e.getValue() : contextPrivacySanitizer.sanitizeForExposure(k, e.getValue());
                proj.putSlot(k, val, e.getSource(), e.getVisibility());
            }
        });
        if (ctx.getEvidenceRecords() != null) for (EvidenceRecord r : ctx.getEvidenceRecords()) {
            if (isVisible(r != null ? r.getToolName() : null, r != null ? r.getVisibility() : null, r != null, sa)) {
                String sum = contextPrivacySanitizer == null ? r.getSummary() : contextPrivacySanitizer.sanitizeSummary(r.getToolName(), r.getSummary());
                Object pay = contextPrivacySanitizer == null ? r.getPayload() : contextPrivacySanitizer.sanitizeForExposure(r.getToolName(), r.getPayload());
                proj.addEvidence(r.getToolName(), r.getSource(), sum, pay, r.getVisibility());
            }
        }
        return proj;
    }

    private boolean isVisible(String key, PlatformContextVisibility vis, boolean nonNull, AgentSubAgent sa) {
        return nonNull && sa != null && sa.visibleVisibilities().contains(vis != null ? vis : PlatformContextVisibility.AGENT_INTERNAL)
                && (sa.visibleSlotKeys().isEmpty() || key == null || sa.visibleSlotKeys().contains(key));
    }

    private AgentAccessContext buildToolAccessContext(AgentContext ctx) {
        Map<String, Object> sc = slotMap(ctx, "session_context"), req = slotMap(ctx, "patient_task_request");
        return AgentAccessContext.builder()
                .groupId(firstText(sc != null ? sc.get("groupId") : null, req != null ? req.get("groupId") : null))
                .userId(firstText(sc != null ? sc.get("userId") : null, req != null ? req.get("userId") : null, ctx != null ? ctx.getDoctorId() : null))
                .tenantId(firstText(sc != null ? sc.get("tenantId") : null, req != null ? req.get("tenantId") : null)).build();
    }

    private PlatformAgentHandoff buildHandoff(String sessionId, String prev, AgentSubAgent next, AgentContext ctx) {
        List<PlatformAgentHandoffItem> items = new ArrayList<>();
        if (ctx != null && ctx.getSlots() != null) {
            for (var entry : ctx.getSlots().entrySet()) {
                if (items.size() >= 8) break;
                if ("current_sub_agent".equals(entry.getKey()) || "sub_agent_handoff".equals(entry.getKey())) continue;
                ContextEntry s = entry.getValue();
                if (s == null || s.getValue() == null) continue;
                Map<String, Object> meta = new LinkedHashMap<>();
                if (s.getUpdatedAt() != null) meta.put("updatedAt", s.getUpdatedAt());
                if (s.getSource() != null) meta.put("source", s.getSource());
                items.add(PlatformAgentHandoffItem.builder().key(entry.getKey()).type(PlatformHandoffItemType.CONTEXT_SLOT)
                        .summary(abbrHandoff(s.getValue(), 180)).payload(s.getValue())
                        .visibility(PlatformContextVisibility.AGENT_INTERNAL).sourceAgentId(s.getSource()).metadata(meta).build());
            }
        }
        if (ctx != null && ctx.getEvidenceRecords() != null) {
            ctx.getEvidenceRecords().stream().filter(r -> r != null && (r.getSummary() != null || r.getPayload() != null)).limit(3)
                    .forEach(r -> items.add(PlatformAgentHandoffItem.builder()
                            .key(r.getToolName() != null ? r.getToolName() : "evidence").type(PlatformHandoffItemType.EVIDENCE)
                            .summary(abbrHandoff(r.getSummary() != null ? r.getSummary() : r.getPayload(), 180))
                            .payload(r.getPayload()).visibility(PlatformContextVisibility.AGENT_INTERNAL)
                            .sourceAgentId(r.getSource()).sourceToolName(r.getToolName())
                            .metadata(r.getRecordedAt() != null ? Map.of("recordedAt", r.getRecordedAt()) : Map.of()).build()));
        }
        return PlatformAgentHandoff.builder().schemaVersion("agent-handoff/v1")
                .handoffId(sessionId + "-" + next.agentId() + "-" + System.currentTimeMillis()).runId(sessionId)
                .fromAgentId(prev).fromAgentName(prev).toAgentId(next.agentId()).toAgentName(next.name())
                .goal(ctx != null ? ctx.getGoal() : null)
                .handoffSummary("向%s交接%d项上下文，目标=%s".formatted(next.name(), items.size(), abbrHandoff(ctx != null ? ctx.getGoal() : null, 80)))
                .createdAt(LocalDateTime.now()).items(items).build();
    }

    private String mockDeepSeekResponse(int step, String cid) {
        return switch (step) {
            case 0 -> """
                    {"protocolVersion":"v1","thinking":"我需要先了解患者的基本信息，包括年龄、性别、目标和当前健康状况。","finished":false,"action":{"toolName":"get_patient_profile","input":{"customerId":"%s"},"reason":"先获取患者基础资料"}}""".formatted(cid);
            case 1 -> """
                    {"protocolVersion":"v1","thinking":"患者35岁女性，目标减重7kg，有高血压病史。BMI 22.8属于正常范围，但有减重目标。我需要查看体重变化趋势来评估进展。","finished":false,"action":{"toolName":"get_weight_history","input":{"customerId":"%s","days":30},"reason":"查看体重趋势"}}""".formatted(cid);
            case 2 -> """
                    {"protocolVersion":"v1","thinking":"体重整体趋势良好，从65kg降到62kg，下降了3kg。但我需要了解患者最近的状态和情绪，看看是否有影响减重的因素。","finished":false,"action":{"toolName":"get_chat_history","input":{"customerId":"%s","limit":10},"reason":"查看近期聊天状态"}}""".formatted(cid);
            default -> """
                    {"protocolVersion":"v1","thinking":"患者出现焦虑情绪，这可能影响了体重管理。结合高血压病史和减重进展，我现在有足够信息生成综合分析了。","finished":true,"finalAnswer":{"summary":"患者35岁女性，当前减重进展总体良好，但近期存在焦虑情绪和短期体重反弹。","keyFindings":["近30天体重总体下降","近期存在焦虑情绪","出现短期体重反弹"],"riskLevel":"MEDIUM","recommendedActions":["继续当前减重计划","关注心理状态","持续监测血压"],"needsAttention":true,"uncertainties":["缺少更完整的饮食和运动执行记录"],"supportingEvidence":["近30天体重总体下降","聊天中出现焦虑描述"],"evidenceSources":["WEIGHT_HISTORY","CHAT_HISTORY"],"inferences":["焦虑可能影响后续减重执行"]}}""";
        };
    }

    private String resolveTaskType(AgentContext ctx, AgentExecutionCommand cmd) {
        if (cmd != null && cmd.getTaskType() != null) return cmd.getTaskType().name();
        Map<String, Object> req = slotMap(ctx, "patient_task_request");
        return req != null && req.get("taskType") != null ? String.valueOf(req.get("taskType")) : null;
    }

    private Object slotVal(AgentContext ctx, String key) {
        ContextEntry e = ctx != null && ctx.getSlots() != null && key != null ? ctx.getSlots().get(key) : null;
        return e != null ? e.getValue() : null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> slotMap(AgentContext ctx, String key) { return slotVal(ctx, key) instanceof Map<?, ?> m ? (Map<String, Object>) m : null; }

    private List<String> slotStrings(AgentContext ctx, String key) {
        return slotVal(ctx, key) instanceof List<?> l ? l.stream().filter(Objects::nonNull).map(String::valueOf).toList() : List.of();
    }

    private void emit(Consumer<AgentStreamEvent> sink, String sid, int step, AgentStreamEventType type, Object data) {
        if (sink != null) sink.accept(AgentStreamEvent.builder().sessionId(sid).step(step).type(type).data(data).timestamp(LocalDateTime.now()).build());
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private String summarizeList(List<?> vals, int maxItems, int maxChars) {
        if (vals == null || vals.isEmpty()) return null;
        int limit = Math.max(16, maxChars);
        return vals.stream().limit(Math.max(1, maxItems))
                .map(v -> "- " + (String.valueOf(v).length() <= limit ? v : String.valueOf(v).substring(0, limit) + "..."))
                .collect(Collectors.joining("\n"));
    }

    private String abbrHandoff(Object v, int max) {
        if (v == null) return "";
        String t = v instanceof String s ? s : JSON.toJSONString(v);
        return t == null ? "" : (t.length() <= max ? t : t.substring(0, Math.max(1, max)) + "...");
    }

    private static String firstText(Object... vals) {
        if (vals == null) return null;
        for (Object v : vals) {
            if (v == null) continue;
            String t = String.valueOf(v).trim();
            if (!t.isEmpty() && !"null".equalsIgnoreCase(t)) return t;
        }
        return null;
    }

    private static String defStr(String s) { return s == null ? "" : s; }
    private record ParsedThought(String responseText, ThoughtResult thoughtResult) {}
}
