package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.PatientFollowUpStatus;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.TaskType;
import com.lx.governance.aichat.metrics.AiChatMetrics;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

@Service
@Slf4j
public class HighRiskFollowUpChat {
    private static final String SAFETY = "若现在有紧急不适，请立即就医或联系当地急救服务，不要等待线上回复。";
    private static final Pattern STATUS_QUESTION = Pattern.compile(
            "(?:请问)?(?:刚才|上次|之前)?(?:那条|这条|那个|这个)?(?:的)?(?:随访提醒|随访|提醒|复核任务|任务|申请)?"
            + "(?:医生(?:已经)?(?:看过|看|处理|回复)(?:了没有|了吗|过了吗|没有)|(?:复核|审核|审批)(?:通过了吗|了吗|结果出来了吗|结果|进度|状态)"
            + "|(?:处理|发送|送达)了吗|(?:现在)?(?:什么进度|什么状态|进度如何|进度|状态)|(?:任务|复核|随访提醒)(?:怎么样了|有结果了吗)|到哪一步了)[？?。！!]*");
    private final RestClient client;
    private final DoctorAssistantAgentEndpoint endpoint;
    private final AiChatMetrics metrics;
    private final AgentDispatchPolicy dispatch;
    private final boolean enabled;
    private final String serviceToken;
    private final HighRiskFollowUpHistoryService history;
    private final SessionContextService sessions;

    public HighRiskFollowUpChat(@Qualifier("doctorAssistantAgentRestClient") RestClient client,
            DoctorAssistantAgentEndpoint endpoint, AiChatMetrics metrics, AgentDispatchPolicy dispatch,
            @Value("${ai-chat.follow-up-reminder.enabled:false}") boolean enabled,
            @Value("${ai-chat.follow-up-reminder.service-token:}") String serviceToken,
            HighRiskFollowUpHistoryService history, SessionContextService sessions) {
        this.client = client; this.endpoint = endpoint; this.metrics = metrics; this.dispatch = dispatch;
        this.enabled = enabled; this.serviceToken = serviceToken; this.history = history; this.sessions = sessions;
    }

    public boolean handles(String message) { return isStatusQuestion(message) || enabled && TaskTriggerRouter.hasHighRiskMedicalSignal(message); }
    private static boolean isStatusQuestion(String msg) { return msg != null && STATUS_QUESTION.matcher(msg.strip()).matches(); }

    public String conversationId(ChatRequest req) {
        if (req.getConversationId() == null || req.getConversationId().isBlank()) {
            UUID id = req.getRequestId() == null ? UUID.randomUUID()
                    : UUID.nameUUIDFromBytes((req.getCustomerId() + "\n" + req.getRequestId()).getBytes(StandardCharsets.UTF_8));
            req.setConversationId(id.toString());
        }
        return req.getConversationId();
    }

    record Receipt(Long taskId, String status) {}
    record Result(String message, PatientFollowUpStatus followUp) {}
    record Progress(String status, boolean delivered) {}
    private record Reply(String message, boolean confirmed, Long taskId, String taskStatus) {
        static Reply known(String m) { return new Reply(m, true, null, null); }
        static Reply unknown(String m) { return new Reply(m, false, null, null); }
    }

    Result reply(ChatRequest req) { conversationId(req); return complete(req, resolveReply(req)); }

    private Reply resolveReply(ChatRequest req) {
        if (isStatusQuestion(req.getMessage())) return progress(req);
        if (!req.isVerifiedPatient() || req.getRequestId() == null || req.getRequestId().isBlank() || serviceToken.isBlank()) {
            return Reply.unknown(unavailable());
        }
        var risk = TaskTriggerDecision.builder().taskType(TaskType.RISK_STRATIFICATION_AND_ESCALATION).build();
        if (!dispatch.evaluate(req, null, risk).invokeAgent()) return Reply.unknown(unavailable());
        try {
            Receipt r = client.post().uri(endpoint.resolve("/internal/patient-tasks/high-risk-follow-up")).header("X-Follow-Up-Token", serviceToken)
                    .body(Map.of("customerId", req.getCustomerId(), "conversationId", req.getConversationId(),
                            "requestId", req.getRequestId(), "patientMessage", req.getMessage()))
                    .retrieve().body(Receipt.class);
            if (r == null || r.taskId() == null || r.status() == null) return Reply.unknown(unavailable());
            return switch (r.status()) {
                case "PENDING" -> new Reply(SAFETY + " 已为你登记随访复核，等待责任医生处理。", true, r.taskId(), r.status());
                case "APPROVED" -> new Reply(SAFETY + " 医生已确认随访提醒，可在站内收件箱查看。", true, r.taskId(), r.status());
                case "REJECTED" -> new Reply(SAFETY + " 医生已完成复核，本次未发送随访提醒。", true, r.taskId(), r.status());
                default -> Reply.unknown(unavailable());
            };
        } catch (RestClientException ex) { return Reply.unknown(unavailable()); }
    }

    private Reply progress(ChatRequest req) {
        if (!req.isVerifiedPatient()) return Reply.unknown("请登录患者账号后，在原会话查询复核进度。");
        String unknown = "暂时无法确认本次会话的复核进度，请稍后再查或直接联系医生。";
        if (serviceToken.isBlank()) return Reply.unknown(unknown);
        try {
            var uri = UriComponentsBuilder.fromUri(endpoint.resolve("/internal/patient-tasks/review-status"))
                    .queryParam("customerId", "{patient}").queryParam("conversationId", "{conversation}")
                    .build(req.getCustomerId(), req.getConversationId());
            Progress res = client.get().uri(uri).header("X-Follow-Up-Token", serviceToken).retrieve().body(Progress.class);
            if (res == null || res.status() == null) return Reply.unknown(unknown);
            return switch (res.status()) {
                case "PENDING" -> Reply.known("本次会话最近一条任务仍在等待医生复核。");
                case "APPROVED" -> Reply.known(res.delivered() ? "医生已批准，随访提醒已送达站内收件箱。" : "医生已批准本次复核任务。");
                case "REJECTED" -> Reply.known("医生已完成复核，本次任务未获批准。");
                case "EXPIRED" -> Reply.known("本次复核任务已过期，请直接联系医生。");
                case "NONE" -> Reply.known("本次会话尚未查到复核任务。");
                default -> Reply.unknown(unknown);
            };
        } catch (RestClientException ex) { metrics.recordAgentFallback("review_status_unavailable"); return Reply.unknown(unknown); }
    }

    Result unavailable(ChatRequest req) {
        conversationId(req);
        return complete(req, Reply.unknown(isStatusQuestion(req.getMessage()) ? "暂时无法查询复核进度，请稍后再试。" : unavailable()));
    }

    private Result complete(ChatRequest req, Reply result) {
        long receivedAt = req.getMessageTimestamp() != null ? req.getMessageTimestamp() : System.currentTimeMillis();
        try { receivedAt = history.record(req, result.message(), result.confirmed()); }
        catch (RuntimeException ex) { log.error("保存随访问答历史失败 - conversationId: {}", req.getConversationId(), ex); }
        try { sessions.recordFollowUpTurn(req, receivedAt, result.taskId(), result.taskStatus()); }
        catch (RuntimeException ex) { log.error("保存随访会话上下文失败 - conversationId: {}", req.getConversationId(), ex); }
        PatientFollowUpStatus status = null;
        if (enabled && req.isVerifiedPatient() && !isStatusQuestion(req.getMessage())) {
            String ts = result.taskStatus() == null ? PatientFollowUpStatus.UNCONFIRMED : result.taskStatus(), rid = req.getRequestId();
            String key = (rid == null || rid.isBlank()) ? null : HighRiskFollowUpHistoryService.turnKey(req.getCustomerId(), req.getConversationId(), rid);
            status = new PatientFollowUpStatus(ts, "APPROVED".equals(ts), key);
        }
        return new Result(result.message(), status);
    }

    private String unavailable() { metrics.recordAgentFallback("high_risk_follow_up_unconfirmed"); return SAFETY + " 当前无法确认随访复核已登记，请直接联系医生。"; }
}
