package com.lx.governance.aichat.acceptance;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.entity.AiChatHistory;
import com.lx.governance.aichat.mapper.AiChatHistoryMapper;
import com.lx.governance.aichat.service.ChatConversationAccess;
import com.lx.governance.aichat.service.ChatHistoryService;
import com.lx.governance.aichat.service.HighRiskFollowUpHistoryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import java.time.LocalDateTime;
import java.util.Locale;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 当前全新结构上的 Java 持久化验收；只连接统一验收器提供的本地临时 MySQL。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
@SpringJUnitConfig(ChatPersistenceMySqlAcceptanceTest.Config.class)
class ChatPersistenceMySqlAcceptanceTest {
    @TestConfiguration
    @EnableTransactionManagement
    @ImportAutoConfiguration(MybatisPlusAutoConfiguration.class)
    @MapperScan(basePackageClasses = AiChatHistoryMapper.class)
    @Import({HighRiskFollowUpHistoryService.class, ChatHistoryService.class, ChatConversationAccess.class})
    static class Config {
        @Bean DataSource dataSource() {
            String url = System.getenv("AI_TEST_MYSQL_URL");
            if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?"))
                throw new IllegalStateException("验收只接受本机隔离 governance 数据库");
            return new DriverManagerDataSource(url, System.getenv("AI_TEST_MYSQL_USERNAME"), System.getenv("AI_TEST_MYSQL_PASSWORD"));
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean DataSourceTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
        @Bean @SuppressWarnings("unchecked") RedisTemplate<String, String> redisTemplate() {
            RedisTemplate<String, String> redis = mock(RedisTemplate.class);
            ValueOperations<String, String> values = mock(ValueOperations.class);
            when(redis.opsForValue()).thenReturn(values);
            return redis;
        }
    }

    @Autowired HighRiskFollowUpHistoryService followUpHistory;
    @Autowired ChatHistoryService history;
    @Autowired ChatConversationAccess access;
    @Autowired DataSourceTransactionManager transactions;
    @Autowired AiChatHistoryMapper mapper;

    private ChatRequest request() {
        ChatRequest request = new ChatRequest();
        request.setCustomerId("chat-" + UUID.randomUUID());
        request.setConversationId("conversation-" + UUID.randomUUID());
        request.setRequestId("request-" + UUID.randomUUID());
        request.setMessage("合成随访问题：字符与引号 \"测试\" 🧪");
        request.setMessageTimestamp(1796000000123L);
        return request;
    }

    @Test void confirmedFollowUpRetryKeepsOneRoundAndFirstReceptionTime() {
        ChatRequest request = request();
        assertEquals(1796000000123L, followUpHistory.record(request, "尚未确认", false));
        request.setMessageTimestamp(1796000000999L);
        assertEquals(1796000000123L, followUpHistory.record(request, "确认结果 🧪", true));
        assertEquals(1796000000123L, followUpHistory.record(request, "迟到的未确认回复", false));
        var response = history.getConversationHistory(request.getCustomerId(), request.getConversationId());
        assertEquals(1, response.getRounds());
        assertEquals(2, response.getMessages().size());
        assertEquals(request.getMessage(), response.getMessages().get(0).getContent());
        var answer = response.getMessages().get(1);
        assertEquals("确认结果 🧪", answer.getContent());
        assertTrue(answer.getFollowUpConfirmed());
        assertNotNull(answer.getFollowUpTurnKey());
        assertNotNull(answer.getTimestamp());
        assertNull(answer.getTotalTokens());
    }

    @Test void rolledBackFollowUpDoesNotBecomeVisibleAndRetryCanCommit() {
        ChatRequest request = request();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            followUpHistory.record(request, "回滚结果", true);
            tx.setRollbackOnly();
        });
        assertThrows(IllegalArgumentException.class,
                () -> history.getConversationHistory(request.getCustomerId(), request.getConversationId()));
        assertTrue(history.listConversations(request.getCustomerId(), 0, 10).isEmpty());
        followUpHistory.record(request, "已提交结果", true);
        assertEquals(1, history.listConversations(request.getCustomerId(), 0, 10).size());
    }

    @Test void persistedConversationOwnershipRejectsAnotherPatientAndCaseVariant() {
        ChatRequest request = request();
        var caller = new MockHttpServletRequest();
        caller.setUserPrincipal(request::getCustomerId);
        caller.addUserRole("PATIENT");
        access.bind(request, caller);
        access.bind(request, caller);
        assertTrue(request.isVerifiedPatient());
        access.requireOwnedConversation(request.getConversationId(), request.getCustomerId());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> access.requireOwnedConversation(request.getConversationId(), "other-" + UUID.randomUUID()))
                .getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> access.requireOwnedConversation(request.getConversationId(), request.getCustomerId().toUpperCase(Locale.ROOT)))
                .getStatusCode().value());
        var other = new MockHttpServletRequest();
        other.setUserPrincipal(() -> "other-patient");
        other.addUserRole("PATIENT");
        ChatRequest attempt = request();
        attempt.setCustomerId("other-patient");
        attempt.setConversationId(request.getConversationId());
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> access.bind(attempt, other)).getStatusCode().value());
    }

    @Test void ordinaryHistoryPreservesTimestampNullTokensAndPatientIsolation() {
        ChatRequest request = request();
        AiChatHistory row = new AiChatHistory();
        row.setCustomerId(request.getCustomerId());
        row.setConversationId(request.getConversationId());
        row.setUserMessage(request.getMessage());
        row.setAiResponse("合成普通回复 🧪");
        row.setCreateTime(LocalDateTime.of(2026, 11, 30, 9, 30, 5));
        row.setPromptTokens(0);
        row.setIsDeleted(0);
        assertEquals(1, mapper.insert(row));
        assertNotNull(row.getId());
        var reply = history.getConversationHistory(request.getCustomerId(), request.getConversationId()).getMessages().get(1);
        assertEquals(row.getCreateTime(), reply.getTimestamp());
        assertEquals(0, reply.getPromptTokens());
        assertNull(reply.getTotalTokens());
        assertNull(reply.getFollowUpTurnKey());
        assertNull(reply.getFollowUpConfirmed());
        assertThrows(IllegalArgumentException.class, () -> history.getConversationHistory(
                request.getCustomerId().toUpperCase(Locale.ROOT), request.getConversationId()));
        assertTrue(history.listConversations(request.getCustomerId().toUpperCase(Locale.ROOT), 0, 10).isEmpty());
    }
}
