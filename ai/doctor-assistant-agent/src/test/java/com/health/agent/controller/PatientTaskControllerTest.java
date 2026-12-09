package com.health.agent.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.agentplatform.model.PlatformContext;
import com.lx.governance.agentplatform.model.PlatformContextChannel;
import com.lx.governance.agentplatform.model.PlatformContextDomain;
import com.lx.governance.agentplatform.model.PlatformContextEvidence;
import com.lx.governance.agentplatform.model.PlatformContextField;
import com.lx.governance.agentplatform.model.PlatformContextVisibility;
import com.lx.governance.agentplatform.model.PlatformToolOutput;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.health.agent.dto.patient.AgentTaskConstraints;
import com.health.agent.dto.patient.DoctorAssistantTaskRequest;
import com.health.agent.dto.patient.DoctorAssistantTaskResponse;
import com.health.agent.dto.patient.DoctorAssistantTaskStatus;
import com.health.agent.dto.patient.TaskType;
import com.health.agent.config.FollowUpReminderProperties;
import com.health.agent.exception.AgentException;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.service.agent.PatientTaskAgentService;

import java.util.concurrent.ExecutorService;

class PatientTaskControllerTest {

    private FollowUpReminderProperties assignments() {
        var properties = new FollowUpReminderProperties();
        properties.getDoctors().put("C001", "D001");
        return properties;
    }

    @Test void serverAssignmentOverridesCallerAndMissingDoctorSkipsExecution() {
        var service = mock(PatientTaskAgentService.class);
        var guard = mock(AgentAccessGuard.class);
        var controller = new PatientTaskController(service, mock(ExecutorService.class), guard,
                mock(AgentMetrics.class), assignments(), new PatientTaskServiceAuth("test-token"));
        var request = DoctorAssistantTaskRequest.builder().customerId("unknown").doctorId("caller")
                .conversationId("c1").build();
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.analyzeStream(request, ""));
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.analyze(request, ""));
        assertEquals("DOCTOR_NOT_ASSIGNED", controller.analyze(request, "test-token").getBody().getFallbackReason());
        controller.analyzeStream(request, "test-token");
        org.mockito.Mockito.verifyNoInteractions(service, guard);
        request.setCustomerId("C001");
        when(guard.acquirePatientTask("C001")).thenReturn(mock(AgentAccessGuard.AccessPermit.class));
        controller.analyze(request, "test-token");
        assertEquals("D001", request.getDoctorId());
        verify(service).analyze(request);
    }

    @Test
    void patientDialogContractAcceptsRequestWithoutDoctorIdForServerSideAssignment() {
        var request = DoctorAssistantTaskRequest.builder().customerId("C001").conversationId("c1")
                .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS).patientMessage("随访").correlationId("r1").build();
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            assertEquals(0, factory.getValidator().validate(request).size());
        }
    }

    @Test
    void shouldDelegatePatientTaskAnalysis() {
        PatientTaskAgentService service = mock(PatientTaskAgentService.class);
        ExecutorService streamExecutor = mock(ExecutorService.class);
        AgentAccessGuard accessGuard = mock(AgentAccessGuard.class);
        AgentMetrics agentMetrics = mock(AgentMetrics.class);
        PatientTaskController controller = new PatientTaskController(service, streamExecutor, accessGuard, agentMetrics, assignments(), new PatientTaskServiceAuth("test-token"));
        when(accessGuard.acquirePatientTask("C001")).thenReturn(mock(AgentAccessGuard.AccessPermit.class));

        DoctorAssistantTaskRequest request = DoctorAssistantTaskRequest.builder()
                .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS)
                .customerId("C001")
                .doctorId("D001")
                .patientMessage("test")
                .conversationId("conv-1")
                .correlationId("corr-1")
                .build();
        DoctorAssistantTaskResponse response = DoctorAssistantTaskResponse.builder()
                .status(DoctorAssistantTaskStatus.SUCCESS)
                .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS)
                .patientSafeReply("safe reply")
                .build();
        when(service.analyze(request)).thenReturn(response);

        ResponseEntity<DoctorAssistantTaskResponse> actual = controller.analyze(request, "test-token");

        assertEquals(HttpStatus.OK, actual.getStatusCode());
        assertEquals(response, actual.getBody());
        verify(service).analyze(request);
    }

    @Test
    void shouldReturnSkippedFallbackWhenPatientTaskEntryIsRejectedAndFallbackAllowed() {
        PatientTaskAgentService service = mock(PatientTaskAgentService.class);
        ExecutorService streamExecutor = mock(ExecutorService.class);
        AgentAccessGuard accessGuard = mock(AgentAccessGuard.class);
        AgentMetrics agentMetrics = mock(AgentMetrics.class);
        PatientTaskController controller = new PatientTaskController(service, streamExecutor, accessGuard, agentMetrics, assignments(), new PatientTaskServiceAuth("test-token"));

        DoctorAssistantTaskRequest request = DoctorAssistantTaskRequest.builder()
                .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS)
                .customerId("C001")
                .doctorId("D001")
                .patientMessage("test")
                .conversationId("conv-1")
                .correlationId("corr-1")
                .constraints(AgentTaskConstraints.builder()
                        .fallbackToDirectChatOnFailure(Boolean.TRUE)
                        .build())
                .build();
        DoctorAssistantTaskResponse fallbackResponse = DoctorAssistantTaskResponse.builder()
                .status(DoctorAssistantTaskStatus.SKIPPED)
                .fallbackReason("PATIENT_TASK_ENTRY_REJECTED")
                .build();
        when(accessGuard.acquirePatientTask("C001"))
                .thenThrow(new AgentException("PATIENT_TASK_OVERLOADED: 当前患者任务分析负载较高，请稍后再试"));
        when(service.buildEntryRejectedResponse(
                request,
                "PATIENT_TASK_ENTRY_REJECTED",
                "PATIENT_TASK_OVERLOADED: 当前患者任务分析负载较高，请稍后再试"))
                .thenReturn(fallbackResponse);

        ResponseEntity<DoctorAssistantTaskResponse> actual = controller.analyze(request, "test-token");

        assertEquals(HttpStatus.OK, actual.getStatusCode());
        assertEquals(DoctorAssistantTaskStatus.SKIPPED, actual.getBody().getStatus());
        assertEquals("PATIENT_TASK_ENTRY_REJECTED", actual.getBody().getFallbackReason());
        verify(service).buildEntryRejectedResponse(
                request,
                "PATIENT_TASK_ENTRY_REJECTED",
                "PATIENT_TASK_OVERLOADED: 当前患者任务分析负载较高，请稍后再试");
    }

    @Test
    void shouldDeserializePlatformContextInHttpTaskRequest() throws Exception {
        PlatformContext ctx = PlatformContext.builder()
                .schemaVersion("platform-context/v1")
                .channel(PlatformContextChannel.SERVICE_TRANSPORT)
                .contextId("ctx:conv-1")
                .conversationId("conv-1")
                .customerId("C001")
                .field(PlatformContextField.builder()
                        .fieldKey("patient_message")
                        .domain(PlatformContextDomain.CONVERSATION_CONTEXT)
                        .visibility(PlatformContextVisibility.AGENT_INTERNAL)
                        .source("PATIENT_MESSAGE")
                        .value("近两周体重没怎么掉")
                        .build())
                .evidences(List.of(PlatformContextEvidence.builder()
                        .evidenceKey("ev-1")
                        .source("MEMORY")
                        .summary("近期记录")
                        .visibility(PlatformContextVisibility.AGENT_INTERNAL)
                        .payload(Map.of("days", 14))
                        .build()))
                .toolOutputs(List.of(PlatformToolOutput.builder()
                        .toolName("get_weight_history")
                        .summary("14天体重记录")
                        .visibility(PlatformContextVisibility.AGENT_INTERNAL)
                        .data(Map.of("count", 14))
                        .evidence(PlatformContextEvidence.builder()
                                .evidenceKey("ev-tool")
                                .source("TOOL")
                                .summary("工具证据")
                                .visibility(PlatformContextVisibility.AGENT_INTERNAL)
                                .build())
                        .build()))
                .build();
        DoctorAssistantTaskRequest source = DoctorAssistantTaskRequest.builder()
                .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS)
                .customerId("C001")
                .patientMessage("近两周体重没怎么掉")
                .conversationId("conv-1")
                .correlationId("corr-1")
                .platformContext(ctx)
                .build();

        ObjectMapper mapper = new ObjectMapper();
        String json = mapper.writeValueAsString(source);
        DoctorAssistantTaskRequest restored = mapper.readValue(json, DoctorAssistantTaskRequest.class);
        assertNotNull(restored.getPlatformContext());
        assertEquals("ctx:conv-1", restored.getPlatformContext().getContextId());
        assertEquals(1, restored.getPlatformContext().getFields().size());
        assertEquals("patient_message", restored.getPlatformContext().getFields().get(0).getFieldKey());
        assertEquals(1, restored.getPlatformContext().getEvidences().size());
        assertEquals(1, restored.getPlatformContext().getToolOutputs().size());

        PatientTaskAgentService service = mock(PatientTaskAgentService.class);
        AgentAccessGuard accessGuard = mock(AgentAccessGuard.class);
        when(accessGuard.acquirePatientTask("C001")).thenReturn(mock(AgentAccessGuard.AccessPermit.class));
        when(service.analyze(any())).thenReturn(DoctorAssistantTaskResponse.builder()
                .status(DoctorAssistantTaskStatus.SUCCESS)
                .patientSafeReply("已分析")
                .build());
        PatientTaskController controller = new PatientTaskController(service, mock(ExecutorService.class),
                accessGuard, mock(AgentMetrics.class), assignments(), new PatientTaskServiceAuth("test-token"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(post("/api/patient-tasks/analyze")
                        .header("X-Follow-Up-Token", "test-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk());
    }
}
