package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.DoctorAssistantTaskRequest;
import com.lx.governance.aichat.dto.DoctorAssistantTaskResponse;
import com.lx.governance.aichat.dto.StreamEvent;
import reactor.core.publisher.Flux;

public interface DoctorAssistantAgentGateway {
    DoctorAssistantTaskResponse analyzePatientTask(DoctorAssistantTaskRequest request);
    Flux<StreamEvent> analyzePatientTaskStream(DoctorAssistantTaskRequest request);
}
