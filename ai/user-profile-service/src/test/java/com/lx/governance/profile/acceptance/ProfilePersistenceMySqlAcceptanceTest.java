package com.lx.governance.profile.acceptance;

import com.lx.governance.profile.entity.UserProfileCandidateFieldEntity;
import com.lx.governance.profile.mapper.UserProfileCandidateFieldMapper;
import com.lx.governance.profile.mapper.UserProfileBehaviorPreferenceMapper;
import com.lx.governance.profile.service.ProfileCandidateFieldService;
import com.lx.governance.profile.service.ProfileCandidateFieldReviewService;
import com.lx.governance.profile.service.RedisProfileService;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.springframework.boot.test.mock.mockito.MockBean;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;

/** 使用统一入口初始化的临时 MySQL；只替换 Redis 边界，不启动整个应用。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = ProfilePersistenceMySqlAcceptanceTest.Config.class)
class ProfilePersistenceMySqlAcceptanceTest {
    @MockBean RedisProfileService redisProfileService;

    @Autowired ProfileCandidateFieldService service;
    @Autowired ProfileCandidateFieldReviewService review;
    @Autowired UserProfileCandidateFieldMapper candidates;
    @Autowired UserProfileBehaviorPreferenceMapper preferences;

    @BeforeEach
    void clearCacheBoundaryCalls() { reset(redisProfileService); }

    @Test
    void auditFailureRollsBackFormalProfileAndCandidateStatus() {
        String customer = identity();
        UserProfileCandidateFieldEntity candidate = candidate(customer, "低盐饮食");

        assertThatThrownBy(() -> review.confirmCandidateField(candidate.getId(), "synthetic-reviewer",
                "manual_confirm", "测".repeat(501))).isInstanceOf(RuntimeException.class);

        assertThat(candidates.selectById(candidate.getId()).getStatus()).isEqualTo("CANDIDATE");
        assertThat(preferences.selectByCustomerId(customer)).isNull();
        assertThat(review.listAuditTrail(candidate.getId())).isEmpty();
        verifyNoInteractions(redisProfileService);
    }

    @Test
    void conflictReviewPersistsFormalValueResolutionAndAudit() {
        String customer = identity();
        UserProfileCandidateFieldEntity mild = candidate(customer, "喜欢清淡饮食");
        UserProfileCandidateFieldEntity spicy = candidate(customer, "喜欢重辣饮食");
        assertThat(spicy.getStatus()).isEqualTo("CONFLICT");
        assertThat(review.listConflicts(spicy.getId())).hasSize(1);
        assertThat(review.listConflicts(spicy.getId()).get(0).getResolutionStatus()).isEqualTo("OPEN");

        review.confirmCandidateField(spicy.getId(), "synthetic-reviewer", "synthetic_confirm", "合成审核");
        assertThat(service.getCurrentFormalValue(customer, "behavior.dietPreference")).isEqualTo("喜欢重辣饮食");
        assertThat(review.listConflicts(spicy.getId()).get(0).getResolutionStatus()).isEqualTo("RESOLVED");
        assertThat(review.buildComparisonView(spicy.getId()).getAudits()).hasSize(1);
        assertThat(review.listAuditTrail(spicy.getId()).get(0).getActionType()).isEqualTo("CONFIRM");
        assertThat(candidates.selectById(spicy.getId()).getReviewedAt()).isNotNull();

        review.rejectCandidateField(mild.getId(), "synthetic-reviewer", "synthetic_reject", "合成驳回");
        assertThat(candidates.selectById(mild.getId()).getStatus()).isEqualTo("REJECTED");
        assertThat(review.listAuditTrail(mild.getId()).get(0).getActionType()).isEqualTo("REJECT");
        assertThat(candidates.selectActiveByCustomerId(customer)).isEmpty();
        assertThat(service.getCurrentFormalValue(customer, "behavior.dietPreference")).isEqualTo("喜欢重辣饮食");
    }

    @Test
    void repeatedEvidenceAutoConfirmsWithinTransaction() {
        String customer = identity();
        UserProfileCandidateFieldEntity candidate = candidate(customer, "喜欢清淡饮食");
        for (int i = 0; i < 5; i++) {
            service.processCandidateField(customer, "behavior.dietPreference", "喜欢清淡饮食", 0.9, "synthetic-test");
        }
        UserProfileCandidateFieldEntity stored = candidates.selectById(candidate.getId());
        assertThat(stored.getHitCount()).isEqualTo(6);
        assertThat(stored.getStatus()).isEqualTo("CONFIRMED");
        assertThat(stored.getReviewedBy()).isEqualTo("SYSTEM");
        assertThat(review.listAuditTrail(candidate.getId())).hasSize(1);
        assertThat(preferences.selectByCustomerId(customer).getDietPreference()).isEqualTo("喜欢清淡饮食");
    }

    @Test
    void firstCheckInStreakCandidateCreatesIntegerPreference() {
        String customer = identity();
        service.processCandidateField(customer, "behavior.checkInStreak", "7", 0.9, "synthetic-test");
        Long candidateId = candidates.selectActiveByCustomerId(customer).get(0).getId();
        review.confirmCandidateField(candidateId, "synthetic-reviewer", "manual_confirm", null);
        assertThat(preferences.selectByCustomerId(customer).getCheckInStreak()).isEqualTo(7);
        assertThat(candidates.selectById(candidateId).getStatus()).isEqualTo("CONFIRMED");
    }

    @Test
    void committedReviewRemainsSuccessfulWhenRedisRefreshFails() {
        String customer = identity();
        UserProfileCandidateFieldEntity candidate = candidate(customer, "喜欢清淡饮食");
        doThrow(new IllegalStateException("合成 Redis 故障")).when(redisProfileService).refreshProfile(customer);
        review.confirmCandidateField(candidate.getId(), "synthetic-reviewer", "manual_confirm", null);
        assertThat(candidates.selectById(candidate.getId()).getStatus()).isEqualTo("CONFIRMED");
        assertThat(preferences.selectByCustomerId(customer).getDietPreference()).isEqualTo("喜欢清淡饮食");
        assertThat(review.listAuditTrail(candidate.getId())).hasSize(1);
    }

    private UserProfileCandidateFieldEntity candidate(String customer, String value) {
        service.processCandidateField(customer, "behavior.dietPreference", value, 0.9, "synthetic-test");
        return candidates.selectActiveByCustomerId(customer).stream()
                .filter(item -> value.equals(item.getRawValue())).findFirst().orElseThrow();
    }

    private static String identity() {
        return "acceptance-" + UUID.randomUUID();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan("com.lx.governance.profile.mapper")
    @Import({ProfileCandidateFieldService.class, ProfileCandidateFieldReviewService.class})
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
    }
}
