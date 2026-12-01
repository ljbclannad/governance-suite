package com.lx.governance.aichat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.springframework.test.util.ReflectionTestUtils;

import com.lx.governance.aichat.client.DeepSeekClient;
import com.lx.governance.aichat.client.UserProfileClientFixed;
import com.lx.governance.aichat.config.ProfileCompletionProperties;
import com.lx.governance.aichat.degradation.DegradationManager;
import com.lx.governance.aichat.degradation.DegradationStrategyExecutor;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.dto.DoctorAssistantTaskResponse;
import com.lx.governance.aichat.dto.ChatGenerationResult;
import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.RetrievalQuery;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.TaskTriggerReason;
import com.lx.governance.aichat.dto.TaskTriggerRoute;
import com.lx.governance.aichat.dto.TaskType;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.metrics.AiChatMetrics;
import com.lx.governance.aichat.entity.AiChatHistory;
import com.lx.governance.aichat.quota.QuotaService;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class AiChatServiceConcurrencyTest {

    @Mock
    private UserProfileClientFixed userProfileClient;
    @Mock
    private MemoryService memoryService;
    @Mock
    private DeepSeekClient deepSeekClient;
    @Mock
    private ChatHistorySearchService searchService;
    @Mock
    private SessionContextService sessionContextService;
    @Mock
    private ProfileDiagnosisService profileDiagnosisService;
    @Mock
    private FollowUpStateManager followUpStateManager;
    @Mock
    private FollowUpResponseBuilder followUpResponseBuilder;
    @Mock
    private ChatAsyncProcessingService chatAsyncProcessingService;
    @Mock
    private ChatRequestIdempotencyService chatRequestIdempotencyService;
    @Mock
    private QuotaService quotaService;
    @Mock
    private DegradationManager degradationManager;
    @Mock
    private DegradationStrategyExecutor degradationStrategyExecutor;
    @Mock
    private LayeredMemoryOrchestrator layeredMemoryOrchestrator;
    @Mock
    private TaskTriggerRouter taskTriggerRouter;
    @Mock
    private MedicalKnowledgeQaService medicalKnowledgeQaService;
    @Mock
    private DoctorAssistantTaskRequestFactory doctorAssistantTaskRequestFactory;
    @Mock
    private DoctorAssistantAgentGateway doctorAssistantAgentGateway;
    @Mock
    private AgentDispatchPolicy agentDispatchPolicy;
    @Mock
    private VisitorIdentityService visitorIdentityService;
    @Mock
    private HighRiskFollowUpChat highRiskFollowUp;

    private AutoCloseable closeable;
    private ExecutorService executorService;
    private AiChatService aiChatService;

    @BeforeEach
    void setUp() {
        closeable = MockitoAnnotations.openMocks(this);
        executorService = Executors.newFixedThreadPool(2);

        ProfileCompletionProperties profileCompletionProperties = new ProfileCompletionProperties();
        profileCompletionProperties.setEnabled(false);

        AiChatMetrics metrics = new AiChatMetrics(new SimpleMeterRegistry());
        ConversationExecutionGuard conversationExecutionGuard = new ConversationExecutionGuard(0L);
        AgentConversationRouteRuntime routeRuntime = new AgentConversationRouteRuntime(
                agentDispatchPolicy,
                true,
                10 * 60 * 1000L);

        aiChatService = new AiChatService(
                userProfileClient,
                deepSeekClient,
                searchService,
                sessionContextService,
                metrics,
                chatAsyncProcessingService,
                conversationExecutionGuard,
                chatRequestIdempotencyService,
                quotaService,
                degradationManager,
                degradationStrategyExecutor,
                layeredMemoryOrchestrator,
                new ChatTurnPolicy(taskTriggerRouter, medicalKnowledgeQaService, routeRuntime, profileCompletionProperties, profileDiagnosisService,
                        followUpStateManager, followUpResponseBuilder, degradationManager, degradationStrategyExecutor),
                doctorAssistantTaskRequestFactory,
                doctorAssistantAgentGateway,
                routeRuntime,
                visitorIdentityService, highRiskFollowUp);

        ReflectionTestUtils.setField(aiChatService, "autoRecommendEnabled", false);
        ReflectionTestUtils.setField(aiChatService, "recommendCount", 3);
        ReflectionTestUtils.setField(aiChatService, "chatExecutor", executorService);

        when(userProfileClient.requestUserProfile(anyString()))
                .thenReturn(new UserProfileDTO());
        when(layeredMemoryOrchestrator.loadMemories(anyString(), anyString(), anyString(), any(), any(), anyBoolean(), anyInt()))
                .thenReturn(LayeredMemories.builder()
                        .shortTermMemories(Collections.emptyList())
                        .longTermMemories(Collections.emptyList())
                        .build());
        when(chatRequestIdempotencyService.executeOrReplay(anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.<Supplier<CompletableFuture<ChatResponse>>>getArgument(2).get());
        when(degradationManager.isFeatureEnabled(anyString())).thenReturn(true);
        when(degradationStrategyExecutor.getMemoryRetrievalCount()).thenReturn(5);
        when(taskTriggerRouter.route(org.mockito.ArgumentMatchers.any(com.lx.governance.aichat.dto.TaskTriggerContext.class))).thenReturn(TaskTriggerDecision.builder()
                .route(TaskTriggerRoute.DIRECT_CHAT)
                .taskType(TaskType.NONE)
                .summary("test_default")
                .build());
        when(medicalKnowledgeQaService.shouldUseKnowledgeQa(any())).thenReturn(false);
        when(visitorIdentityService.ensureCustomerId(any())).thenAnswer(invocation ->
                invocation.<ChatRequest>getArgument(0).getCustomerId());
        when(visitorIdentityService.isVisitor(any())).thenReturn(false);
        when(doctorAssistantTaskRequestFactory.buildPatientDialogRequest(any(), any(), any(), any(), any(), anyString()))
                .thenAnswer(invocation -> com.lx.governance.aichat.dto.DoctorAssistantTaskRequest.builder()
                        .taskType(invocation.<TaskTriggerDecision>getArgument(4).getTaskType())
                        .conversationId(invocation.<ChatRequest>getArgument(0).getConversationId())
                        .correlationId(invocation.getArgument(5))
                        .source(com.lx.governance.aichat.dto.AgentTaskSource.PATIENT_DIALOG_AI_CHAT)
                        .sessionContext(invocation.getArgument(1))
                        .profileSnapshot(invocation.getArgument(2))
                        .memorySnapshot(invocation.getArgument(3))
                        .triggerDecision(invocation.getArgument(4))
                        .build());
        when(doctorAssistantAgentGateway.analyzePatientTask(any())).thenReturn(
                com.lx.governance.aichat.dto.DoctorAssistantTaskResponse.builder()
                        .status(com.lx.governance.aichat.dto.DoctorAssistantTaskStatus.SUCCESS)
                        .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS)
                        .patientSafeReply("建议继续观察并补充近一周血糖记录。")
                        .patientVisibleEvidence(List.of(
                                com.lx.governance.aichat.dto.PatientVisibleEvidence.builder()
                                        .title("血糖复盘建议")
                                        .summary("建议继续记录近 3 天血糖变化。")
                                        .source("HEALTH_KNOWLEDGE")
                                        .trustLevel("HIGH")
                                        .build()))
                        .needsHumanReview(Boolean.FALSE)
                        .build());
        when(agentDispatchPolicy.evaluate(
                org.mockito.ArgumentMatchers.any(com.lx.governance.aichat.dto.ChatRequest.class),
                org.mockito.ArgumentMatchers.any(com.lx.governance.aichat.dto.SessionContext.class),
                org.mockito.ArgumentMatchers.any(com.lx.governance.aichat.dto.TaskTriggerDecision.class)))
                .thenReturn(new AgentDispatchPolicy.Decision(true, "gray_enabled"));
        doNothing().when(sessionContextService).recordTaskTriggerDecision(anyString(), any(), any(), any());
        doNothing().when(sessionContextService).updateContext(anyString(), anyString(), anyString(), any(), any());
        doNothing().when(sessionContextService).recordAgentOutcome(anyString(), any(), any(), any());
    }

    @AfterEach
    void tearDown() throws Exception {
        executorService.shutdownNow();
        closeable.close();
    }

    @Test
    void postProcessingRejectionPreservesReplyHistoryAndQuota() throws Exception {
        var history = Mockito.mock(com.lx.governance.aichat.mapper.AiChatHistoryMapper.class);
        var memory = Mockito.mock(MemoryService.class);
        var post = new ChatAsyncProcessingService(history,
                Mockito.mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class), memory,
                task -> { throw new RejectedExecutionException("模拟后处理线程池满"); }, visitorIdentityService);
        ReflectionTestUtils.setField(aiChatService, "chatAsyncProcessingService", post);
        when(sessionContextService.getOrCreateContext(any(), any(), any(), any(), any(), any()))
                .thenReturn(SessionContext.builder().conversationId("c").userIntent("fact_query").build());
        var generated = new ChatGenerationResult();
        generated.setAnswer("已生成回复");
        generated.setConversationId("c");
        var metadata = new ChatGenerationResult.Metadata();
        metadata.setUsage("prompt_tokens=10, completion_tokens=5, total_tokens=15");
        generated.setMetadata(metadata);
        when(deepSeekClient.chat(any(), any(), any(), any(LayeredMemories.class))).thenReturn(generated);
        var request = buildRequest("c");
        request.setRequestId("request-1");
        request.setMessageTimestamp(Long.MAX_VALUE);
        var response = aiChatService.handleChatRequest(request).get(3, TimeUnit.SECONDS);
        assertTrue(response.getSuccess());
        assertEquals("已生成回复", response.getMessage());
        assertTrue(request.getMessageTimestamp() < Long.MAX_VALUE);
        var saved = ArgumentCaptor.forClass(AiChatHistory.class);
        verify(history).insert(saved.capture());
        assertEquals(10, saved.getValue().getPromptTokens());
        assertEquals(5, saved.getValue().getCompletionTokens());
        assertEquals(15, saved.getValue().getTotalTokens());
        verify(quotaService).consumeQuota(request.getCustomerId(), "c", "request-1", 10, 5);
        Mockito.verifyNoInteractions(memory);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "general_health_consultation"})
    void degradedIntentOrProfileDoesNotReplaceReplyWithProfileQuestions(String intent) throws Exception {
        var policy = ReflectionTestUtils.getField(aiChatService, "policy");
        var completion = (ProfileCompletionProperties) ReflectionTestUtils.getField(policy, "completion");
        completion.setEnabled(true);
        when(sessionContextService.getOrCreateContext(any(), any(), any(), any(), any(), any()))
                .thenReturn(SessionContext.builder().conversationId("degraded-sync").userIntent(intent).build());
        when(userProfileClient.requestUserProfile(any()))
                .thenThrow(new RuntimeException("模拟画像服务不可用"));
        var generated = new ChatGenerationResult();
        generated.setAnswer("健康档案是健康信息记录。");
        generated.setConversationId("degraded-sync");
        when(deepSeekClient.chat(any(), any(), any(), any(LayeredMemories.class))).thenReturn(generated);
        var request = buildRequest("degraded-sync");
        request.setMessage("什么是健康档案？");
        var result = aiChatService.handleChatRequest(request).get(3, TimeUnit.SECONDS);
        assertTrue(result.getSuccess());
        assertEquals("健康档案是健康信息记录。", result.getMessage());
        Mockito.verifyNoInteractions(profileDiagnosisService, followUpStateManager, followUpResponseBuilder);
        if ("unknown".equals(intent)) {
            Mockito.verifyNoInteractions(userProfileClient);
        } else {
            verify(userProfileClient).requestUserProfile(request.getCustomerId());
        }
    }

    @Test
    void pendingReviewSkipsMemoryRetrieval() throws Exception {
        var request = new ChatRequest();
        request.setConversationId("pending-conversation");
        request.setCustomerId("customer-1");
        request.setGroupId("group-1");
        request.setMessage("合成复核请求");
        when(sessionContextService.getOrCreateContext(any(), any(), any(), any(), any(), any()))
                .thenReturn(SessionContext.builder().conversationId("pending-conversation").userIntent("fact_query")
                        .lastAgentPendingTaskId(123L).lastAgentReviewStatus("PENDING_APPROVAL")
                        .lastAgentOutcomeAt(System.currentTimeMillis()).build());
        when(taskTriggerRouter.route(any(com.lx.governance.aichat.dto.TaskTriggerContext.class))).thenReturn(TaskTriggerDecision.builder()
                .route(TaskTriggerRoute.DOCTOR_ASSISTANT_AGENT).taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS).build());
        when(agentDispatchPolicy.evaluate(any(), any(), any())).thenReturn(new AgentDispatchPolicy.Decision(true, "allowed"));
        assertEquals(ChatTurnPolicy.PENDING_REPLY, aiChatService.handleChatRequest(request).get(3, TimeUnit.SECONDS).getMessage());
        Mockito.verifyNoInteractions(layeredMemoryOrchestrator);
    }

    @Test
    void knowledgeReplySkipsMemoryRetrieval() throws Exception {
        var request = new ChatRequest();
        request.setConversationId("knowledge-conversation");
        request.setCustomerId("customer-1");
        request.setGroupId("group-1");
        request.setMessage("合成知识问题");
        when(sessionContextService.getOrCreateContext(any(), any(), any(), any(), any(), any()))
                .thenReturn(SessionContext.builder().conversationId("knowledge-conversation").userIntent("fact_query").build());
        when(medicalKnowledgeQaService.shouldUseKnowledgeQa(any())).thenReturn(true);
        when(medicalKnowledgeQaService.answer(any(), any())).thenReturn(
                new MedicalKnowledgeQaService.QaResult("知识回复", List.of(), false, false, null,
                        new com.lx.governance.aichat.dto.ChatGenerationResult.TokenUsage(10, 5, 15)));
        assertEquals("知识回复", aiChatService.handleChatRequest(request).get(3, TimeUnit.SECONDS).getMessage());
        verify(quotaService).consumeQuota(eq("customer-1"), eq("knowledge-conversation"), anyString(), eq(10), eq(5));
        var saved = org.mockito.ArgumentCaptor.forClass(com.lx.governance.aichat.dto.ChatGenerationResult.class);
        verify(chatAsyncProcessingService).handleChatCompleted(eq(request), saved.capture(), any());
        assertEquals(15, saved.getValue().getMetadata().resolveTokenUsage().totalTokens());
        Mockito.verifyNoInteractions(layeredMemoryOrchestrator);
    }

    @Test
    void highRiskReplyPrecedesCacheAndProfileQuestions() throws Exception {
        var request = buildRequest("c1");
        request.setMessage("胸痛");
        when(highRiskFollowUp.handles("胸痛")).thenReturn(true);
        when(highRiskFollowUp.conversationId(request)).thenReturn("c1");
        when(highRiskFollowUp.reply(request)).thenReturn(new HighRiskFollowUpChat.Result("请及时就医。", null));
        assertEquals("请及时就医。", aiChatService.handleChatRequest(request).get(2, TimeUnit.SECONDS).getMessage());
        Mockito.verifyNoInteractions(deepSeekClient, userProfileClient, degradationStrategyExecutor);
    }

    @Test
    void shouldCaptureCachedResponseWithoutAffectingReplyWhenCollectorFails() throws Exception {
        var collector = org.mockito.Mockito.mock(com.lx.governance.aichat.evaluation.ChatEvaluationCollector.class);
        ReflectionTestUtils.setField(aiChatService, "evaluationCollector", collector);
        ChatRequest request = buildRequest("capture-cached");
        ChatResponse cached = ChatResponse.success("缓存回复", "capture-cached");
        when(degradationStrategyExecutor.getCachedResponse(any(), any())).thenReturn(cached);
        org.mockito.Mockito.doThrow(new IllegalStateException("采集不可用"))
                .when(collector).complete(request, cached, null);

        assertEquals(cached, aiChatService.handleChatRequest(request).get(1, TimeUnit.SECONDS));
        org.mockito.Mockito.verify(collector).begin(request);
        org.mockito.Mockito.verify(collector).complete(request, cached, null);
    }

    @Test
    void shouldRejectConcurrentRequestForSameConversation() throws Exception {
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        SessionContext context = SessionContext.builder()
                .conversationId("conv-1")
                .customerId("customer-1")
                .groupId("group-1")
                .conversationPhase("consulting")
                .userIntent("一般咨询")
                .complexity("simple")
                .build();

        when(sessionContextService.getOrCreateContext(anyString(), anyString(), anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> {
                    firstEntered.countDown();
                    releaseFirst.await(2, TimeUnit.SECONDS);
                    return context;
                });

        when(deepSeekClient.chat(any(), any(), any(),
                org.mockito.ArgumentMatchers.<com.lx.governance.aichat.dto.LayeredMemories>any())).thenAnswer(invocation -> {
            ChatRequest request = invocation.getArgument(0);
            ChatGenerationResult response = new ChatGenerationResult();
            response.setAnswer("ok");
            response.setConversationId(request.getConversationId());
            return response;
        });

        ChatRequest request = buildRequest("conv-1");
        CompletableFuture<ChatResponse> firstFuture =
                CompletableFuture.supplyAsync(() -> aiChatService.handleChatRequest(request).join(), executorService);

        assertTrue(firstEntered.await(1, TimeUnit.SECONDS));

        ChatResponse secondResponse = aiChatService.handleChatRequest(buildRequest("conv-1")).get(1, TimeUnit.SECONDS);
        assertFalse(secondResponse.getSuccess());
        assertEquals("对话正在处理中，请稍后重试: 当前会话正在处理中，请稍后再试", secondResponse.getErrorMessage());

        releaseFirst.countDown();
        ChatResponse firstResponse = firstFuture.get(2, TimeUnit.SECONDS);
        assertTrue(firstResponse.getSuccess());

        verify(chatAsyncProcessingService, times(1)).handleChatCompleted(any(), any(), anyString());
    }

    @Test
    void shouldAllowNextRequestAfterConversationCompletes() throws Exception {
        SessionContext context = SessionContext.builder()
                .conversationId("conv-2")
                .customerId("customer-1")
                .groupId("group-1")
                .conversationPhase("consulting")
                .userIntent("一般咨询")
                .complexity("simple")
                .build();

        when(sessionContextService.getOrCreateContext(anyString(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(context);
        when(deepSeekClient.chat(any(), any(), any(),
                org.mockito.ArgumentMatchers.<com.lx.governance.aichat.dto.LayeredMemories>any())).thenAnswer(invocation -> {
            ChatRequest request = invocation.getArgument(0);
            ChatGenerationResult response = new ChatGenerationResult();
            response.setAnswer("ok");
            response.setConversationId(request.getConversationId());
            return response;
        });

        ChatResponse firstResponse = aiChatService.handleChatRequest(buildRequest("conv-2")).get(1, TimeUnit.SECONDS);
        ChatResponse secondResponse = aiChatService.handleChatRequest(buildRequest("conv-2")).get(1, TimeUnit.SECONDS);

        assertTrue(firstResponse.getSuccess());
        assertTrue(secondResponse.getSuccess());
        verify(chatAsyncProcessingService, times(2)).handleChatCompleted(any(), any(), anyString());
    }

    @Test
    void shouldUseRewrittenQueryForMemoryRetrieval() throws Exception {
        SessionContext context = SessionContext.builder()
                .conversationId("conv-3")
                .customerId("customer-1")
                .groupId("group-1")
                .currentTopic("减重管理")
                .userIntent("饮食建议")
                .conversationPhase("consulting")
                .complexity("complex")
                .build();

        when(sessionContextService.getOrCreateContext(anyString(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(context);
        when(deepSeekClient.chat(any(), any(), any(),
                org.mockito.ArgumentMatchers.<com.lx.governance.aichat.dto.LayeredMemories>any())).thenAnswer(invocation -> {
            ChatRequest request = invocation.getArgument(0);
            ChatGenerationResult response = new ChatGenerationResult();
            response.setAnswer("ok");
            response.setConversationId(request.getConversationId());
            return response;
        });
        when(layeredMemoryOrchestrator.loadMemories(eq("group-1"), eq("customer-1"), eq("那我这种情况晚饭怎么吃？"), any(), any(), eq(true), eq(5)))
                .thenReturn(LayeredMemories.builder()
                        .shortTermMemories(List.of("当前话题: 减重管理"))
                        .longTermMemories(Collections.emptyList())
                        .build());

        ChatRequest request = new ChatRequest();
        request.setConversationId("conv-3");
        request.setCustomerId("customer-1");
        request.setGroupId("group-1");
        request.setMessage("那我这种情况晚饭怎么吃？");

        ChatResponse response = aiChatService.handleChatRequest(request).get(1, TimeUnit.SECONDS);

        assertTrue(response.getSuccess());
        verify(layeredMemoryOrchestrator).loadMemories(eq("group-1"), eq("customer-1"), eq("那我这种情况晚饭怎么吃？"), eq(context), any(UserProfileDTO.class), eq(true), eq(5));
    }

    @Test
    void shouldEvaluateTaskTriggerOnNormalChatMainPath() throws Exception {
        SessionContext context = SessionContext.builder()
                .conversationId("conv-4")
                .customerId("customer-1")
                .groupId("group-1")
                .conversationPhase("follow_up")
                .userIntent("随访分析")
                .complexity("complex")
                .build();

        when(sessionContextService.getOrCreateContext(anyString(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(context);
        when(taskTriggerRouter.route(org.mockito.ArgumentMatchers.any(com.lx.governance.aichat.dto.TaskTriggerContext.class))).thenReturn(TaskTriggerDecision.builder()
                .route(TaskTriggerRoute.DOCTOR_ASSISTANT_AGENT)
                .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS)
                .reasons(List.of(TaskTriggerReason.EXPLICIT_ANALYSIS_REQUEST))
                .summary("命中随访分析升级条件")
                .build());
        when(deepSeekClient.chat(any(), any(), any(),
                org.mockito.ArgumentMatchers.<com.lx.governance.aichat.dto.LayeredMemories>any())).thenAnswer(invocation -> {
            ChatRequest request = invocation.getArgument(0);
            ChatGenerationResult response = new ChatGenerationResult();
            response.setAnswer("已先按普通对话回复");
            response.setConversationId(request.getConversationId());
            return response;
        });

        ChatRequest request = new ChatRequest();
        request.setConversationId("conv-4");
        request.setCustomerId("customer-1");
        request.setGroupId("group-1");
        request.setMessage("请帮我分析一下最近一周的血糖变化");

        ChatResponse response = aiChatService.handleChatRequest(request).get(1, TimeUnit.SECONDS);

        assertTrue(response.getSuccess());
        verify(taskTriggerRouter, atLeastOnce()).route(org.mockito.ArgumentMatchers.any(com.lx.governance.aichat.dto.TaskTriggerContext.class));
        verify(sessionContextService).recordTaskTriggerDecision(eq("conv-4"), any(TaskTriggerDecision.class), any(), any());
        verify(doctorAssistantTaskRequestFactory).buildPatientDialogRequest(eq(request), eq(context), any(UserProfileDTO.class), any(), any(TaskTriggerDecision.class), anyString());
        verify(doctorAssistantAgentGateway).analyzePatientTask(any());
    }

    @Test
    void shouldUpdateContextAndTriggerAsyncProcessingWhenAgentReturnsSuccess() throws Exception {
        var collector = org.mockito.Mockito.mock(com.lx.governance.aichat.evaluation.ChatEvaluationCollector.class);
        ReflectionTestUtils.setField(aiChatService, "evaluationCollector", collector);
        SessionContext context = SessionContext.builder()
                .conversationId("conv-5")
                .customerId("customer-1")
                .groupId("group-1")
                .conversationPhase("follow_up")
                .userIntent("随访分析")
                .complexity("complex")
                .build();

        when(sessionContextService.getOrCreateContext(anyString(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(context);
        when(taskTriggerRouter.route(org.mockito.ArgumentMatchers.any(com.lx.governance.aichat.dto.TaskTriggerContext.class))).thenReturn(TaskTriggerDecision.builder()
                .route(TaskTriggerRoute.DOCTOR_ASSISTANT_AGENT)
                .taskType(TaskType.PATIENT_FOLLOW_UP_ANALYSIS)
                .reasons(List.of(TaskTriggerReason.EXPLICIT_ANALYSIS_REQUEST))
                .summary("命中随访分析升级条件")
                .build());

        ChatRequest request = new ChatRequest();
        request.setConversationId("conv-5");
        request.setCustomerId("customer-1");
        request.setGroupId("group-1");
        request.setMessage("请帮我分析一下最近一周的体重变化");

        ChatResponse response = aiChatService.handleChatRequest(request).get(1, TimeUnit.SECONDS);

        assertTrue(response.getSuccess());
        assertEquals("建议继续观察并补充近一周血糖记录。", response.getMessage());
        assertEquals(1, response.getPatientVisibleEvidence().size());
        assertEquals("血糖复盘建议", response.getPatientVisibleEvidence().get(0).getTitle());
        verify(collector).context(eq(request), eq(context), any(TaskTriggerDecision.class));
        verify(collector).agent(eq(request), any(DoctorAssistantTaskResponse.class));
        verify(collector).complete(request, response, null);
        verify(sessionContextService).updateContext(
                eq("conv-5"),
                eq("请帮我分析一下最近一周的体重变化"),
                eq("建议继续观察并补充近一周血糖记录。"),
                isNull(),
                eq(request.getMessageTimestamp()));
        verify(chatAsyncProcessingService).handleChatCompleted(eq(request), any(ChatGenerationResult.class), anyString());
    }

    @Test
    void shouldFastFailWhenChatExecutorIsOverloaded() throws Exception {
        SessionContext context = SessionContext.builder()
                .conversationId("conv-overload")
                .customerId("customer-1")
                .groupId("group-1")
                .conversationPhase("consulting")
                .userIntent("一般咨询")
                .complexity("simple")
                .build();

        when(sessionContextService.getOrCreateContext(anyString(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(context);

        ReflectionTestUtils.setField(aiChatService, "chatExecutor", (Executor) command -> {
            throw new RejectedExecutionException("chatExecutor 已饱和");
        });

        ChatResponse response = aiChatService.handleChatRequest(buildRequest("conv-overload"))
                .get(1, TimeUnit.SECONDS);

        assertFalse(response.getSuccess());
        assertEquals("当前服务负载较高，请稍后再试", response.getErrorMessage());
    }

    private ChatRequest buildRequest(String conversationId) {
        ChatRequest request = new ChatRequest();
        request.setConversationId(conversationId);
        request.setCustomerId("customer-1");
        request.setGroupId("group-1");
        request.setMessage("我头疼");
        return request;
    }
}
