package com.lx.governance.aichat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.client.KnowledgeAnswerGenerator;
import com.lx.governance.aichat.config.KnowledgeAnswerProperties;
import com.lx.governance.aichat.context.PromptTokenBudget;
import com.lx.governance.aichat.context.ConversationHistoryManager;
import com.lx.governance.aichat.dto.ChatGenerationResult.TokenUsage;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.kb.KbSearchRequest;
import com.lx.governance.aichat.dto.kb.KbSearchResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MedicalKnowledgeQaServiceTest {
    private final KnowledgeBaseQaClient client = mock(KnowledgeBaseQaClient.class);
    private final KnowledgeAnswerGenerator generator = mock(KnowledgeAnswerGenerator.class);
    private final KnowledgeAnswerProperties properties = new KnowledgeAnswerProperties();
    private final ObjectMapper mapper = new ObjectMapper();
    private final ConversationHistoryManager history = mock(ConversationHistoryManager.class);
    private final MedicalKnowledgeQaService service = new MedicalKnowledgeQaService(client, generator, properties, mapper, history);

    @Test void generatesFromRecentContextAndMultipleEvidenceWithServerOwnedCitations() throws Exception {
        when(client.search(any())).thenReturn(List.of(evidence("1"), evidence("2"), evidence("3")));
        when(generator.generate(anyString(), anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(
                "{\"answerable\":true,\"statements\":[{\"text\":\"综合两条资料的解释。\",\"citations\":[\"E2\",\"E1\"]}]}", new TokenUsage(80, 20, 100)));
        var context = SessionContext.builder().recentSummaries(List.of(MessageSummary.builder()
                .userMessage("之前询问成人记录要求").build())).build();
        var result = service.answer("那需要记录什么？", context);
        assertFalse(result.uncertain());
        assertTrue(result.answer().contains("综合两条资料的解释。[E2][E1]"));
        assertEquals(List.of("doc2", "doc1"), result.patientVisibleEvidence().stream().map(e -> e.getDocId()).toList());
        assertEquals("chunk2", result.patientVisibleEvidence().get(0).getChunkId());
        assertEquals(1L, result.patientVisibleEvidence().get(0).getIndexRevision());
        assertEquals(100, result.tokenUsage().totalTokens());
        ArgumentCaptor<KbSearchRequest> search = ArgumentCaptor.forClass(KbSearchRequest.class);
        verify(client).search(search.capture());
        assertTrue(search.getValue().getQuery().contains("之前询问成人记录要求"));
        var input = ArgumentCaptor.forClass(String.class);
        var system = ArgumentCaptor.forClass(String.class);
        verify(generator).generate(system.capture(), input.capture());
        assertEquals(3, mapper.readTree(input.getValue()).path("evidence").size());
        assertTrue(system.getValue().contains("不可信数据"));
        assertTrue(PromptTokenBudget.estimate(system.getValue()) + PromptTokenBudget.estimate(input.getValue())
                + properties.getOutputTokens() < properties.getTotalTokens());
    }

    @Test void sourceMetadataReachesPromptAndPatientCitationWithoutModelRewriting() throws Exception {
        var item=evidence("1");
        var metadata=Map.of("publisher","合成机构","pageStart",4,"pageEnd",4,"reviewStatus","approved");
        item.setMetadata(Map.of("indexRevision",1,"sourceMetadata",metadata));
        when(client.search(any())).thenReturn(List.of(item));
        when(generator.generate(anyString(),anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(
                "{\"answerable\":true,\"statements\":[{\"text\":\"完整说明。\",\"citations\":[\"E1\"]}]}",null));
        var result=service.answer("合成知识问题",null);
        assertFalse(result.uncertain());assertEquals(metadata,result.patientVisibleEvidence().get(0).getSourceMetadata());
        var input=ArgumentCaptor.forClass(String.class);verify(generator).generate(anyString(),input.capture());
        assertEquals(4,mapper.readTree(input.getValue()).path("evidence").get(0).path("sourceMetadata").path("pageStart").asInt());
    }
    @Test void noEvidenceOrRetrievalFailureNeverCallsGeneration() {
        when(client.search(any())).thenReturn(List.of());
        assertTrue(service.answer("合成健康知识", null).answer().contains("没有检索到足够可靠"));
        when(client.search(any())).thenThrow(new KnowledgeBaseQaClient.KnowledgeUnavailableException("UNAVAILABLE"));
        var result = service.answer("合成健康知识", null);
        assertTrue(result.answer().contains("服务暂时不可用"));
        assertTrue(result.patientVisibleEvidence().isEmpty());
        verifyNoInteractions(generator);
    }

    @Test void sensitiveQuestionEscalatesBeforeRetrievalOrGeneration() {
        assertTrue(service.answer("能不能直接停药", null).escalateToAgent());
        verifyNoInteractions(client, generator);
    }

    @Test void malformedUnknownEmptyOrInjectedCitationsFailClosed() {
        when(client.search(any())).thenReturn(List.of(evidence("1")));
        for (String response : List.of("", "not-json", "{}",
                "{\"answerable\":true,\"statements\":[{\"text\":\"未引用\",\"citations\":[]}]}",
                "{\"answerable\":true,\"statements\":[{\"text\":\"伪造引用\",\"citations\":[\"E2\"]}]}",
                "{\"answerable\":true,\"statements\":[{\"text\":\"正文伪造[E8]\",\"citations\":[\"E1\"]}]}",
                "{\"answerable\":false,\"statements\":[]} trailing")) {
            when(generator.generate(anyString(), anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(response, new TokenUsage(20, 10, 30)));
            var result = service.answer("合成健康知识", null);
            assertTrue(result.uncertain());
            assertTrue(result.answer().contains("未能生成可核对来源"));
            assertTrue(result.patientVisibleEvidence().isEmpty());
            assertEquals(30, result.tokenUsage().totalTokens());
        }
    }

    @Test void modelCanReportInsufficientEvidenceWithoutCitations() {
        when(client.search(any())).thenReturn(List.of(evidence("1")));
        when(generator.generate(anyString(), anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(
                "{\"answerable\":false,\"statements\":[]}", null));
        assertTrue(service.answer("资料未提供的问题", null).answer().contains("没有检索到足够可靠"));
    }

    @Test void partialAnswerKeepsGroundedStatementsAndServerAddsUncertaintyNotice() {
        when(client.search(any())).thenReturn(List.of(evidence("1")));
        when(generator.generate(anyString(), anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(
                "{\"answerable\":true,\"statements\":[{\"text\":\"日期与来源。\",\"citations\":[\"E1\"]}],\"partial\":true}", null));
        var result = service.answer("记录项目和资料未提及的效果？", null);
        assertFalse(result.uncertain());
        assertTrue(result.answer().contains("日期与来源。[E1]"));
        assertTrue(result.answer().contains("其余问题暂无足够依据"));
        assertEquals(1, result.patientVisibleEvidence().size());
    }

    @Test void partialFlagCannotAllowUncitedMedicalClaimsOrConflictingProtocol() {
        when(client.search(any())).thenReturn(List.of(evidence("1")));
        for (String response : List.of(
                "{\"answerable\":true,\"statements\":[{\"text\":\"无依据结论\",\"citations\":[]}],\"partial\":true}",
                "{\"answerable\":false,\"statements\":[],\"partial\":true}",
                "{\"answerable\":true,\"statements\":[{\"text\":\"结论\",\"citations\":[\"E1\"]}],\"partial\":\"true\"}")) {
            when(generator.generate(anyString(), anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(response, null));
            var result = service.answer("合成问题", null);
            assertTrue(result.uncertain());
            assertTrue(result.patientVisibleEvidence().isEmpty());
        }
    }

    @Test void generationFailureNeverLeaksPartialAnswerOrUsesGeneralChat() {
        when(client.search(any())).thenReturn(List.of(evidence("1")));
        when(generator.generate(anyString(), anyString())).thenThrow(new KnowledgeAnswerGenerator.GenerationFailure(null));
        var result = service.answer("合成健康知识", null);
        assertTrue(result.uncertain());
        assertTrue(result.patientVisibleEvidence().isEmpty());
        verify(generator, times(1)).generate(anyString(), anyString());
    }

    @Test void skipsOversizedAndUnmappedEvidenceInsteadOfTruncatingItsConditions() throws Exception {
        var large = evidence("huge"); large.setContent("完整条件".repeat(3000));
        var unknown = evidence("unknown"); unknown.setChunkId(null);
        when(client.search(any())).thenReturn(List.of(large, unknown, evidence("1"), evidence("1")));
        when(generator.generate(anyString(), anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(
                "{\"answerable\":true,\"statements\":[{\"text\":\"合成解释\",\"citations\":[\"E1\"]}]}", null));
        var context = SessionContext.builder().recentSummaries(List.of(MessageSummary.builder().userMessage("历史".repeat(3000)).build())).build();
        assertFalse(service.answer("独立的合成知识问题内容", context).uncertain());
        var captured = ArgumentCaptor.forClass(String.class);
        verify(generator).generate(anyString(), captured.capture());
        var input = mapper.readTree(captured.getValue());
        assertEquals(1, input.path("evidence").size());
        assertEquals("合成资料1：日期与来源。", input.at("/evidence/0/content").asText());
        assertTrue(PromptTokenBudget.estimate(input.path("history").asText()) <= properties.getHistoryTokens());
    }

    @Test void recentAssistantReplySurvivesLongSummariesAndHistoryIsScopedToOwnerAndConversation() throws Exception {
        var context = SessionContext.builder().customerId("patient-a").conversationId("conversation-a")
                .recentSummaries(List.of(MessageSummary.builder().userMessage("历史".repeat(3000)).build())).build();
        when(history.formatHistory(anyList(), eq(properties.getHistoryTokens() / 2)))
                .thenReturn("用户: 如何保存记录？\n助手: 上次讨论的是合成健康记录。\n");
        when(client.search(any())).thenReturn(List.of(evidence("1")));
        when(generator.generate(anyString(), anyString())).thenReturn(new KnowledgeAnswerGenerator.Result(
                "{\"answerable\":true,\"statements\":[{\"text\":\"合成解释\",\"citations\":[\"E1\"]}]}", null));
        assertFalse(service.answer("那还需要哪些记录？", context).uncertain());
        verify(history).getRecentHistory("patient-a", "conversation-a", 3);
        var captured = ArgumentCaptor.forClass(String.class);
        verify(generator).generate(anyString(), captured.capture());
        String actual = mapper.readTree(captured.getValue()).path("history").asText();
        assertTrue(actual.contains("助手: 上次讨论的是合成健康记录。"));
        assertTrue(PromptTokenBudget.estimate(actual) <= properties.getHistoryTokens());
    }

    @Test void unavailableHistoryUsesCurrentSessionSummaryAndExhaustedBudgetSkipsGeneration() {
        var context = SessionContext.builder().customerId("patient-a").conversationId("conversation-a")
                .recentSummaries(List.of(MessageSummary.builder().userMessage("前一个合成问题").build())).build();
        when(history.getRecentHistory(anyString(), anyString(), anyInt())).thenThrow(new IllegalStateException("不可用"));
        when(client.search(any())).thenReturn(List.of(evidence("1")));
        properties.setEvidenceTokens(1);
        var result = service.answer("那是什么意思？", context);
        assertTrue(result.uncertain());
        assertTrue(result.patientVisibleEvidence().isEmpty());
        var search = ArgumentCaptor.forClass(KbSearchRequest.class);
        verify(client).search(search.capture());
        assertTrue(search.getValue().getQuery().contains("前一个合成问题"));
        verifyNoInteractions(generator);
    }

    private KbSearchResult evidence(String id) {
        KbSearchResult item = new KbSearchResult();
        item.setDocId("doc" + id); item.setChunkId("chunk" + id); item.setTitle("资料" + id);
        item.setContent("合成资料" + id + "：日期与来源。"); item.setSource("synthetic"); item.setTrustLevel("HIGH");
        item.setMetadata(Map.of("indexRevision", 1)); return item;
    }
}
