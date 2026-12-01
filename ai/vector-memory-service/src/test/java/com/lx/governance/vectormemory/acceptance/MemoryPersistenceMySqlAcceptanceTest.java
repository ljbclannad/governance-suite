package com.lx.governance.vectormemory.acceptance;

import com.lx.governance.vectormemory.application.governance.MemoryLifecycleGovernanceService;
import com.lx.governance.vectormemory.domain.lifecycle.ConfirmedMemoryMaintenanceService;
import com.lx.governance.vectormemory.entity.AiGroupMemoryEntity;
import com.lx.governance.vectormemory.entity.AiGroupMemoryCandidateEntity;
import com.lx.governance.vectormemory.entity.AiGroupMemoryConflictEntity;
import com.lx.governance.vectormemory.entity.AiGroupMemoryReviewAuditEntity;
import com.lx.governance.vectormemory.mapper.AiGroupMemoryCandidateMapper;
import com.lx.governance.vectormemory.mapper.AiGroupMemoryConflictMapper;
import com.lx.governance.vectormemory.mapper.AiGroupMemoryReviewAuditMapper;
import java.util.List;
import com.lx.governance.vectormemory.mapper.AiGroupMemoryMapper;
import com.lx.governance.vectormemory.integration.storage.RedisMemoryIndexService;
import com.lx.governance.vectormemory.integration.storage.VectorStoreService;
import com.lx.governance.vectormemory.support.observability.MemoryLifecycleAuditService;
import com.lx.governance.vectormemory.support.observability.MemoryLifecycleMetricsService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.UUID;
import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.springframework.boot.test.mock.mockito.MockBean;

/** 使用真实 MySQL / MyBatis / Spring 事务，仅替换 Redis 与向量存储边界。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = MemoryPersistenceMySqlAcceptanceTest.Config.class)
class MemoryPersistenceMySqlAcceptanceTest {
    @MockBean RedisMemoryIndexService redisMemoryIndexService;
    @MockBean VectorStoreService vectorStoreService;

    @Autowired MemoryLifecycleGovernanceService service;
    @Autowired AiGroupMemoryMapper memories;
    @Autowired AiGroupMemoryCandidateMapper candidates;
    @Autowired AiGroupMemoryConflictMapper conflicts;
    @Autowired AiGroupMemoryReviewAuditMapper audits;

    @Test
    void archiveRestoreAndLogicalDeletePersistStateAndAudit() {
        AiGroupMemoryEntity memory = memory(identity(), identity(), "合成饮食记录");
        memories.insert(memory);
        assertThat(memory.getId()).isPositive();

        service.archiveMemory(memory.getId(), "synthetic-reviewer", "manual_archive", "合成归档");
        assertThat(memories.selectByGroupIdAndCustomerId(memory.getGroupId(), memory.getCustomerId())).isEmpty();
        assertThat(memories.selectById(memory.getId()).getArchivedAt()).isNotNull();
        assertThat(service.listMemories(memory.getGroupId(), memory.getCustomerId(), "ARCHIVED"))
                .extracting(AiGroupMemoryEntity::getId).containsExactly(memory.getId());

        service.restoreMemory(memory.getId(), "synthetic-reviewer", "manual_restore", "合成恢复");
        AiGroupMemoryEntity restored = memories.selectById(memory.getId());
        assertThat(restored.getLifecycleStatus()).isEqualTo("CONFIRMED");
        assertThat(restored.getArchivedAt()).isNull();
        assertThat(restored.getArchiveReason()).isNull();
        assertThat(restored.getExpiresAt()).isEqualTo(memory.getExpiresAt());
        assertThat(restored.getConfidenceScore()).isEqualByComparingTo("0.850");
        assertThat(memories.selectByGroupIdAndCustomerId(memory.getGroupId(), memory.getCustomerId())).hasSize(1);

        service.deleteMemory(memory.getId(), "synthetic-reviewer", "manual_delete", "合成删除");
        assertThat(memories.selectById(memory.getId()).getIsDeleted()).isEqualTo(1);
        assertThat(service.listMemories(memory.getGroupId(), memory.getCustomerId(), null)).isEmpty();
        assertThat(service.getMemoryHistory(memory.getId()).getEvents())
                .extracting(event -> event.getEventType())
                .containsExactlyInAnyOrder("MANUAL_ARCHIVED", "RESTORED", "MANUAL_DELETED");
    }

    @Test
    void summaryLinkAndMergeKeepEvidenceAndAuditConsistent() {
        String customer = identity();
        String group = identity();
        AiGroupMemoryEntity evidence = memory(customer, group, "合成原始证据");
        memories.insert(evidence);
        AiGroupMemoryEntity summary = memory(customer, group, "合成摘要");
        summary.setMemoryRepresentation("SUMMARY");
        summary.setSummaryGroupKey("synthetic-diet");
        summary.setSummaryOfMemoryId(evidence.getId());
        memories.insert(summary);
        AiGroupMemoryEntity stored = memories.selectSummaryByGroupKey(group, customer, "synthetic-diet");
        assertThat(stored.getId()).isEqualTo(summary.getId());
        assertThat(stored.getSummaryOfMemoryId()).isEqualTo(evidence.getId());

        service.mergeMemories(evidence.getId(), summary.getId(), "synthetic-reviewer", "manual_merge", "合成归并");
        AiGroupMemoryEntity merged = memories.selectById(summary.getId());
        assertThat(merged.getSourceCount()).isEqualTo(2);
        assertThat(merged.getEvidenceCount()).isEqualTo(2);
        assertThat(merged.getSummaryOfMemoryId()).isEqualTo(evidence.getId());
        assertThat(memories.selectById(evidence.getId()).getSupersededBy()).isEqualTo(summary.getId());
        assertThat(memories.selectById(evidence.getId()).getLifecycleStatus()).isEqualTo("ARCHIVED");
        assertThat(service.getMemoryHistory(summary.getId()).getEvents()).hasSize(1);
        assertThat(service.getMemoryHistory(evidence.getId()).getEvents()).hasSize(1);

        AiGroupMemoryEntity other = memory(identity(), group, "隔离用户的证据");
        memories.insert(other);
        assertThatThrownBy(() -> service.mergeMemories(other.getId(), summary.getId(),
                "synthetic-reviewer", "manual_merge", null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(memories.selectById(other.getId()).getLifecycleStatus()).isEqualTo("CONFIRMED");
    }

    @Test
    void auditFailureRollsBackArchive() {
        AiGroupMemoryEntity memory = memory(identity(), identity(), "合成回滚证据");
        memories.insert(memory);
        assertThatThrownBy(() -> service.archiveMemory(memory.getId(), "测".repeat(1100),
                "manual_archive", "合成归档")).isInstanceOf(RuntimeException.class);
        assertThat(memories.selectById(memory.getId()).getLifecycleStatus()).isEqualTo("CONFIRMED");
        assertThat(memories.selectById(memory.getId()).getArchivedAt()).isNull();
        assertThat(service.getMemoryHistory(memory.getId()).getEvents()).isEmpty();
    }

    @Test
    void candidateComparisonLoadsConflictReviewAndFormalLink() {
        String customer = identity();
        String group = identity();
        AiGroupMemoryEntity formal = memory(customer, group, "合成正式饮食记忆");
        memories.insert(formal);
        AiGroupMemoryCandidateEntity candidate = new AiGroupMemoryCandidateEntity();
        candidate.setCustomerId(customer);
        candidate.setGroupId(group);
        candidate.setMemoryType("DIET");
        candidate.setMemoryKey("synthetic-diet");
        candidate.setNormalizedKey("synthetic-diet");
        candidate.setNormalizedValue("清淡");
        candidate.setPolarity("POSITIVE");
        candidate.setMemoryContent("合成候选饮食记忆");
        candidate.setConfidenceScore(new BigDecimal("0.850"));
        candidate.setWorthinessScore(new BigDecimal("0.900"));
        candidate.setStatus("CONFLICT");
        candidate.setLifecycleStatus("CONFLICT");
        candidate.setHitCount(1);
        candidate.setSourceCount(1);
        candidate.setEvidenceCount(1);
        candidate.setLastSeenAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        candidates.insert(candidate);
        assertThat(candidates.selectLatestByNormalized(customer, group, "synthetic-diet", "清淡").getId())
                .isEqualTo(candidate.getId());
        AiGroupMemoryConflictEntity conflict = new AiGroupMemoryConflictEntity();
        conflict.setCustomerId(customer);
        conflict.setGroupId(group);
        conflict.setCandidateId(candidate.getId());
        conflict.setConflictTargetType("CONFIRMED");
        conflict.setConflictTargetId(formal.getId());
        conflict.setConflictReason("synthetic_conflict");
        conflict.setConflictScore(new BigDecimal("0.900"));
        conflict.setResolutionStatus("OPEN");
        conflicts.insert(conflict);
        candidates.updateStatus(candidate.getId(), "CONFIRMED", "synthetic-reviewer", LocalDateTime.now(), formal.getId());
        AiGroupMemoryReviewAuditEntity audit = new AiGroupMemoryReviewAuditEntity();
        audit.setCandidateId(candidate.getId());
        audit.setCustomerId(customer);
        audit.setGroupId(group);
        audit.setActionType("CONFIRM");
        audit.setResultStatus("CONFIRMED");
        audit.setReviewer("synthetic-reviewer");
        audit.setRelatedFormalId(formal.getId());
        audits.insert(audit);
        var view = service.getCandidateLifecycleView(candidate.getId());
        assertThat(view.getCandidate().getStatus()).isEqualTo("CONFIRMED");
        assertThat(view.getCandidate().getConfidenceScore()).isEqualByComparingTo("0.850");
        assertThat(view.getConflicts()).hasSize(1);
        assertThat(view.getAudits()).hasSize(1);
        assertThat(view.getAudits().get(0).getRelatedFormalId()).isEqualTo(formal.getId());
        assertThat(view.getRelatedFormalMemory().getId()).isEqualTo(formal.getId());
        assertThat(service.listCandidates(group, customer, List.of("CONFIRMED"))).hasSize(1);
        assertThat(service.listCandidates(group, identity(), List.of("CONFIRMED"))).isEmpty();
    }

    private static AiGroupMemoryEntity memory(String customer, String group, String content) {
        AiGroupMemoryEntity entity = new AiGroupMemoryEntity();
        entity.setCustomerId(customer);
        entity.setGroupId(group);
        entity.setMemoryType("DIET");
        entity.setMemoryKey("synthetic-diet");
        entity.setMemoryContent(content);
        entity.setMemoryRepresentation("EVIDENCE");
        entity.setLifecycleStatus("CONFIRMED");
        entity.setRetentionPolicy("STANDARD");
        entity.setDecayScore(new BigDecimal("0.100"));
        entity.setConfidenceScore(new BigDecimal("0.850"));
        entity.setSourceCount(1);
        entity.setEvidenceCount(1);
        entity.setConflictStatus("NONE");
        entity.setExtractedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        entity.setExpiresAt(LocalDateTime.of(2027, 1, 1, 0, 0));
        entity.setIsDeleted(0);
        return entity;
    }

    private static String identity() { return "acceptance-" + UUID.randomUUID(); }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan("com.lx.governance.vectormemory.mapper")
    @Import({MemoryLifecycleGovernanceService.class, ConfirmedMemoryMaintenanceService.class,
            MemoryLifecycleAuditService.class, MemoryLifecycleMetricsService.class})
    static class Config {
        @Bean DataSource dataSource() {
            String url = System.getenv("AI_TEST_MYSQL_URL");
            if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?")) {
                throw new IllegalArgumentException("MySQL 验收仅允许本地 127.0.0.1 governance 临时库");
            }
            return new DriverManagerDataSource(url, System.getenv("AI_TEST_MYSQL_USERNAME"),
                    System.getenv("AI_TEST_MYSQL_PASSWORD"));
        }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source) throws Exception {
            SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/*.xml"));
            return factory.getObject();
        }
        @Bean DataSourceTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
        @Bean MeterRegistry meterRegistry() { return new SimpleMeterRegistry(); }
    }
}
