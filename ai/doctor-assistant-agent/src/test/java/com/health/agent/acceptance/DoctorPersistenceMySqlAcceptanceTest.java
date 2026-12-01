package com.health.agent.acceptance;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.health.agent.mapper.AgentExecutionLogMapper;
import com.health.agent.mapper.PendingTaskMapper;
import com.health.agent.model.AgentExecutionLog;
import com.health.agent.model.PatientProfile;
import com.health.agent.model.PrescriptionRecord;
import com.health.agent.service.agent.AgentApprovalResumeState;
import com.health.agent.service.agent.AgentAuditService;
import com.health.agent.service.agent.AgentSessionService;
import com.health.agent.service.agent.AgentSessionWorkflowService;
import com.health.agent.service.agent.HighRiskFollowUpService;
import com.health.agent.service.agent.PendingTaskService;
import com.health.agent.service.tool.PatientService;
import com.lx.governance.agentplatform.runtime.ApprovalResumeExecutor;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/** 真实 MySQL 上的当前初始化结构验收；模型恢复被禁止，事务与 Mapper 均使用真实实现。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
@SpringJUnitConfig(DoctorPersistenceMySqlAcceptanceTest.Config.class)
class DoctorPersistenceMySqlAcceptanceTest {
    @TestConfiguration
    @EnableTransactionManagement(proxyTargetClass = true)
    @ImportAutoConfiguration(MybatisPlusAutoConfiguration.class)
    @MapperScan(basePackageClasses = PendingTaskMapper.class)
    @Import({HighRiskFollowUpService.class, AgentSessionService.class, AgentSessionWorkflowService.class,
            PendingTaskService.class, AgentAuditService.class, PatientService.class})
    static class Config {
        @Bean DataSource dataSource() {
            String url = System.getenv("AI_TEST_DOCTOR_MYSQL_URL");
            if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/doctor_assistant(?:\\?.*)?")) {
                throw new IllegalStateException("验收只接受本机隔离 doctor_assistant 数据库");
            }
            return new DriverManagerDataSource(url, System.getenv("AI_TEST_MYSQL_USERNAME"), System.getenv("AI_TEST_MYSQL_PASSWORD"));
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean DataSourceTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean ApprovalResumeExecutor<AgentApprovalResumeState> resumeExecutor() {
            return (session, task) -> { throw new AssertionError("随访提醒不能恢复模型执行"); };
        }
    }

    @Autowired HighRiskFollowUpService followUps;
    @Autowired AgentSessionService sessions;
    @Autowired PendingTaskService tasks;
    @Autowired PatientService patients;
    @Autowired AgentExecutionLogMapper auditMapper;
    @Autowired AgentAuditService audits;
    @Autowired DataSourceTransactionManager transactions;

    private final String patient = "mysql-patient-" + UUID.randomUUID();
    private final String doctor = "mysql-doctor-" + UUID.randomUUID();
    private final String conversation = "conversation-" + UUID.randomUUID();
    private final String evidence = "合成随访证据，包含引号 \"测试\" 与换行\n🧪";

    private HighRiskFollowUpService.Receipt open() {
        return followUps.open(patient, "request-1", conversation, evidence, doctor);
    }

    @Test void concurrentRequestsPersistOnePendingTaskWithJsonAndNullableFields() throws Exception {
        var receipts = concurrently(this::open);
        assertEquals(receipts.get(0), receipts.get(1));
        var task = tasks.getById(receipts.get(0).taskId());
        assertEquals("PENDING", task.getStatus());
        assertEquals(evidence, JSON.parseObject(task.getInputJson()).getString("patientMessage"));
        assertEquals(conversation, JSON.parseObject(task.getInputJson()).getString("conversationId"));
        assertNotNull(task.getCreatedAt());
        assertNull(task.getReviewedAt());
        assertNull(task.getReviewComment());
        assertNull(task.getExpireAt());
        var session = sessions.getById(task.getAgentSessionId());
        assertEquals("PAUSED", session.getStatus());
        assertEquals(patient, JSON.parseObject(session.getContextJson()).getString("customerId"));
        assertEquals(1, sessions.listByCustomer(patient, 10).size());
        assertEquals(1, tasks.listBySession(session.getId()).size());
        assertNull(session.getCompletedAt());
        assertTrue(followUps.inbox(patient, Long.MAX_VALUE).isEmpty());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> followUps.open(patient, "request-1", conversation, "另一份证据", doctor)).getStatusCode().value());
    }

    @Test void concurrentApprovalCommitsOneReceiptAndAuditForExactPatient() throws Exception {
        long taskId = open().taskId();
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> followUps.review(taskId, "other-doctor", true, null)).getStatusCode().value());
        var approvals = concurrently(() -> followUps.review(taskId, doctor, true, null));
        assertEquals(approvals.get(0), approvals.get(1));
        var inbox = followUps.inbox(patient, Long.MAX_VALUE);
        assertEquals(1, inbox.size());
        assertEquals(taskId, inbox.get(0).receiptId());
        assertNotNull(inbox.get(0).deliveredAt());
        assertTrue(followUps.inbox(patient, taskId).isEmpty());
        assertTrue(followUps.inbox(patient.toUpperCase(Locale.ROOT), Long.MAX_VALUE).isEmpty());
        assertEquals(new HighRiskFollowUpService.ReviewProgress("APPROVED", true), followUps.latestProgress(patient, conversation));
        assertEquals("NONE", followUps.latestProgress(patient.toUpperCase(Locale.ROOT), conversation).status());
        var task = tasks.getById(taskId);
        assertNotNull(task.getReviewedAt());
        assertNull(task.getReviewComment());
        assertEquals("COMPLETED", sessions.getById(task.getAgentSessionId()).getStatus());
        assertNotNull(sessions.getById(task.getAgentSessionId()).getCompletedAt());
        var logs = auditMapper.selectList(new LambdaQueryWrapper<AgentExecutionLog>().eq(AgentExecutionLog::getPendingTaskId, taskId));
        assertEquals(1, logs.size());
        assertEquals("APPROVED", logs.get(0).getApprovalStatus());
        assertNotNull(logs.get(0).getReviewedAt());
        assertEquals(evidence, JSON.parseObject(logs.get(0).getToolInputJson()).getString("patientMessage"));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> followUps.review(taskId, doctor, false, "相反决定")).getStatusCode().value());
    }

    @Test void rollbackRestoresPendingSessionTaskAndAuditThenRejectionDoesNotDeliver() {
        long taskId = open().taskId();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            followUps.review(taskId, doctor, true, "回滚批准");
            tx.setRollbackOnly();
        });
        var task = tasks.getById(taskId);
        assertEquals("PENDING", task.getStatus());
        assertNull(task.getReviewedAt());
        assertNull(task.getReviewComment());
        assertEquals("PAUSED", sessions.getById(task.getAgentSessionId()).getStatus());
        assertNull(sessions.getById(task.getAgentSessionId()).getCompletedAt());
        var audit = auditMapper.selectOne(new LambdaQueryWrapper<AgentExecutionLog>().eq(AgentExecutionLog::getPendingTaskId, taskId));
        assertEquals("PENDING", audit.getApprovalStatus());
        assertNull(audit.getReviewedAt());
        assertTrue(followUps.inbox(patient, Long.MAX_VALUE).isEmpty());
        assertEquals("REJECTED", followUps.review(taskId, doctor, false, "合成拒绝理由").status());
        assertEquals("REJECTED", followUps.review(taskId, doctor, false, "重复提交").status());
        assertEquals("合成拒绝理由", tasks.getById(taskId).getReviewComment());
        assertEquals(new HighRiskFollowUpService.ReviewProgress("REJECTED", false), followUps.latestFollowUp(patient, conversation));
        assertTrue(followUps.inbox(patient, Long.MAX_VALUE).isEmpty());
    }

    @Test void profileAndPrescriptionRoundTripJsonUnicodeTimeAndNullThroughPatientService() {
        var timestamp = LocalDateTime.of(2026, 11, 30, 10, 15, 20);
        var profile = PatientProfile.builder().customerId(patient).name("合成患者 🧪")
                .chronicDiseases("[\"合成病史\",\"含引号\\\"内容\"]").allergies("[]")
                .createdAt(timestamp).updatedAt(timestamp).build();
        patients.saveProfile(profile);
        var storedProfile = patients.getProfile(patient);
        assertEquals(JSON.parseArray(profile.getChronicDiseases()), JSON.parseArray(storedProfile.getChronicDiseases()));
        assertEquals(List.of(), JSON.parseArray(storedProfile.getAllergies()));
        assertNull(storedProfile.getHeight());
        assertEquals(timestamp, storedProfile.getCreatedAt());
        var prescription = PrescriptionRecord.builder().customerId(patient).doctorId(doctor)
                .medication("合成处方 🧪").dosage("合成剂量").duration("合成时长").createdAt(timestamp).build();
        patients.savePrescription(prescription);
        assertNotNull(prescription.getId());
        var stored = patients.getPrescriptionHistory(patient, 5);
        assertEquals(1, stored.size());
        assertEquals(prescription, stored.get(0));
        assertNull(stored.get(0).getNotes());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            patients.savePrescription(PrescriptionRecord.builder().customerId(patient).doctorId(doctor)
                    .medication("应回滚").createdAt(timestamp.plusSeconds(1)).build());
            tx.setRollbackOnly();
        });
        assertEquals(1, patients.getPrescriptionHistory(patient, 5).size());
    }

    @Test void toolAuditPersistsFullRuntimeStatusesWithoutTruncation() {
        List<String> statuses = List.of("IDEMPOTENT_REPLAY", "INVALID_TOOL_INPUT", "TOOL_ACCESS_DENIED", "RESUME_CONTEXT_UPDATED");
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            for (String status : statuses) {
                audits.recordToolExecution(conversation, patient, doctor, "合成审计契约", "synthetic-tool",
                        "{}", null, "LOW", status);
            }
            var records = auditMapper.selectList(new LambdaQueryWrapper<AgentExecutionLog>()
                    .eq(AgentExecutionLog::getCustomerId, patient).orderByAsc(AgentExecutionLog::getId));
            assertEquals(statuses, records.stream().map(AgentExecutionLog::getResultStatus).toList());
            tx.setRollbackOnly();
        });
        assertTrue(auditMapper.selectList(new LambdaQueryWrapper<AgentExecutionLog>()
                .eq(AgentExecutionLog::getCustomerId, patient)).isEmpty());
    }

    private static <T> List<T> concurrently(Callable<T> action) throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<T> work = () -> { start.await(); return action.call(); };
            var first = pool.submit(work);
            var second = pool.submit(work);
            start.countDown();
            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
