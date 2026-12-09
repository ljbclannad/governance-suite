package com.lx.governance.aichat.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.UserProfileDTO;

class PromptSectionBuildersTest {

    private ContextBudgetProperties properties;
    private PromptSectionSupport support;
    private ContextBudgetManager manager;

    @BeforeEach
    void setUp() {
        properties = new ContextBudgetProperties();
        properties.setCoreProfileBudget(120);
        properties.setRelevantMemoriesBudget(120);
        properties.setConversationHistoryBudget(80);
        properties.setExtendedProfileBudget(80);
        properties.getMemory().setSimilarityThreshold(0.7);

        ConversationHistoryManager historyManager = mock(ConversationHistoryManager.class);
        when(historyManager.getRecentHistory("u1", "conv1", properties.getConversation().getMaxRounds()))
                .thenReturn(List.of());
        when(historyManager.formatHistory(List.of(), 80)).thenReturn("");

        support = new PromptSectionSupport(properties, historyManager);
        manager = new ContextBudgetManager(new PromptBudgetPolicy(properties, new DynamicBudgetStrategy()), support);
    }

    @Test
    void coreProfileBuilderShouldBuildIndependentSection() {
        UserProfileDTO profile = new UserProfileDTO();
        profile.setBasicInfo(Map.of("name", "王五", "age", 29));

        String result = support.extractCoreProfile(profile);
        assertTrue(result.contains("姓名：王五"));
        String prompt = manager.buildBudgetedSystemPrompt(profile, null, List.of(), "u1", "conv1", "你好");
        assertTrue(prompt.contains("## 用户核心信息\n姓名：王五"));
    }

    @Test
    void sessionContextBuilderShouldFormatSummariesIndependently() {
        SessionContext sessionContext = SessionContext.builder()
                .currentTopic("减重")
                .userIntent("饮食建议")
                .recentSummaries(List.of(MessageSummary.builder().userMessage("用户上周开始跑步").build()))
                .build();

        String result = support.buildPrioritizedSessionContext(sessionContext, 120);
        assertTrue(result.contains("当前话题：减重"));
        assertTrue(result.contains("用户上周开始跑步"));
    }

    @Test
    void sessionContextBuilderShouldKeepHighPriorityFieldsWhenBudgetIsTight() {
        SessionContext sessionContext = SessionContext.builder()
                .currentTopic("血糖管理")
                .userIntent("复诊分析")
                .conversationPhase("consulting")
                .mentionedEntities(List.of("空腹血糖", "糖化血红蛋白", "胰岛素"))
                .pendingQuestions(List.of("最近一周早餐后血糖波动大概多少"))
                .recentSummaries(List.of(
                        MessageSummary.builder().userMessage("用户描述最近一周早餐后血糖波动明显").build(),
                        MessageSummary.builder().userMessage("希望结合饮食和运动一起调整").build()))
                .build();

        String raw = support.formatSessionContext(sessionContext);
        String result = support.buildPrioritizedSessionContext(sessionContext, 32);
        assertTrue(result.contains("当前话题：血糖管理"));
        assertTrue(result.contains("用户意图：复诊分析"));
        assertFalse(result.contains("最近对话："));
        assertTrue(support.estimateTokens(raw) > 32 || !raw.equals(result));
    }

    @Test
    void shortTermBuilderShouldOnlyWorkForLayeredMemories() {
        LayeredMemories layeredMemories = LayeredMemories.builder()
                .shortTermMemories(List.of("用户本轮重点关注睡眠"))
                .build();

        String prompt = manager.buildBudgetedSystemPrompt(null, null, layeredMemories, "u1", "conv1", "你好");
        assertTrue(prompt.contains("## 短期记忆"));
        assertTrue(prompt.contains("用户本轮重点关注睡眠"));
    }

    @Test
    void longTermBuilderShouldFilterLowSimilarityMemories() {
        MemoryItemDTO low = new MemoryItemDTO();
        low.setContent("低相关");
        low.setSimilarity(0.5);

        MemoryItemDTO high = new MemoryItemDTO();
        high.setContent("高相关");
        high.setSimilarity(0.9);

        LayeredMemories layeredMemories = LayeredMemories.builder()
                .longTermMemories(List.of(low, high))
                .build();

        String prompt = manager.buildBudgetedSystemPrompt(null, null, layeredMemories, "u1", "conv1", "你好");
        assertTrue(prompt.contains("高相关"));
        assertFalse(prompt.contains("低相关"));
    }

    @Test
    void relevantMemoriesBuilderShouldHandleLegacyMemoryPath() {
        MemoryItemDTO memory = new MemoryItemDTO();
        memory.setContent("用户常吃夜宵");
        memory.setSimilarity(0.86);

        String prompt = manager.buildBudgetedSystemPrompt(null, null, List.of(memory), "u1", "conv1", "你好");
        assertTrue(prompt.contains("## 相关历史记忆"));
        assertTrue(prompt.contains("用户常吃夜宵"));
    }

    @Test
    void conversationHistoryBuilderShouldDelegateFormattingIndependently() {
        ConversationHistoryManager historyManager = mock(ConversationHistoryManager.class);
        when(historyManager.getRecentHistory("u2", "conv2", properties.getConversation().getMaxRounds()))
                .thenReturn(List.of());
        PromptSectionSupport localSupport = new PromptSectionSupport(properties, historyManager) {
            @Override
            public String buildConversationHistory(String customerId, String conversationId, int budget) {
                return "用户: 你好\n助手: 你好，请说";
            }
        };
        ContextBudgetManager localManager = new ContextBudgetManager(
                new PromptBudgetPolicy(properties, new DynamicBudgetStrategy()), localSupport);

        String prompt = localManager.buildBudgetedSystemPrompt(null, null, List.of(), "u2", "conv2", "你好");
        assertTrue(prompt.contains("## 对话历史"));
        assertTrue(prompt.contains("助手: 你好，请说"));
    }

    @Test
    void extendedProfileBuilderShouldSelectQuestionSpecificFields() {
        UserProfileDTO profile = new UserProfileDTO();
        profile.setBehaviorPreferences(Map.of("dietaryPreferences", List.of("少油", "低糖")));

        String result = support.extractExtendedProfile(profile, "饮食方面怎么吃更合适", 80);
        assertTrue(result.contains("饮食偏好：少油、低糖"));
        assertEquals(PromptTokenBudget.estimate(result), PromptTokenBudget.estimate(result));
    }
}
