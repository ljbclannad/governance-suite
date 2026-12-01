package com.health.agent.service.tool;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.health.agent.client.KnowledgeBaseClient;
import com.health.agent.dto.kb.KbSearchResult;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.model.HealthKnowledge;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 健康知识服务。
 * 仅使用受管知识库；依赖失败通过异常向工具运行时报告。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HealthKnowledgeService {

    private final KnowledgeBaseClient knowledgeBaseClient;
    private final AgentMetrics agentMetrics;

    /**
     * 根据主题查询健康知识
     */
    public List<HealthKnowledge> getByTopic(String topic, int limit) {
        log.debug("查询健康知识: limit={}", limit);
        return searchKnowledgeBase(topic, limit);
    }

    /**
     * 根据分类查询健康知识
     */
    public List<HealthKnowledge> getByCategory(String category, int limit) {
        log.info("查询健康知识: category={}, limit={}", category, limit);
        return searchKnowledgeBase(category, limit);
    }

    /**
     * 全文搜索健康知识
     */
    public List<HealthKnowledge> searchByKeyword(String keyword, int limit) {
        log.debug("搜索健康知识: limit={}", limit);
        return searchKnowledgeBase(keyword, limit);
    }

    public List<HealthKnowledge> searchMedicalKnowledge(String query, int limit) {
        return searchKnowledgeBase(query, limit, "doctor_workflow", "doctor_assistant", "HIGH", List.of("guideline", "consensus", "web"));
    }

    public List<HealthKnowledge> searchMedicationGuidance(String query, int limit) {
        return searchKnowledgeBase(query, limit, "medication", "doctor_assistant", "HIGH", List.of("drug_label", "guideline"));
    }

    public List<HealthKnowledge> searchFollowUpProtocol(String query, int limit) {
        return searchKnowledgeBase(query, limit, "doctor_workflow", "doctor_assistant", "HIGH", List.of("guideline", "faq", "hospital"));
    }

    public List<HealthKnowledge> searchRedFlagGuideline(String query, int limit) {
        return searchKnowledgeBase(query, limit, "risk_triage", "doctor_assistant", "HIGH", List.of("rule", "guideline", "hospital"));
    }

    private List<HealthKnowledge> searchKnowledgeBase(String query, int limit) {
        return searchKnowledgeBase(query, limit, null, null, null, null);
    }

    private List<HealthKnowledge> searchKnowledgeBase(
            String query,
            int limit,
            String retrievalProfile,
            String applicableScope,
            String trustLevel,
            List<String> sourceTypes) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        if (!knowledgeBaseClient.isEnabled()) throw new IllegalStateException("医学知识检索未配置，无法取得证据");
        long startNanos = System.nanoTime();
        try {
            List<HealthKnowledge> knowledgeList = knowledgeBaseClient
                    .searchMedicalKnowledge(query, limit, retrievalProfile, applicableScope, trustLevel, sourceTypes)
                    .stream()
                    .map(this::toHealthKnowledge)
                    .collect(Collectors.toList());
            recordKnowledgeRetrieval("knowledge_base", knowledgeList.isEmpty() ? "empty" : "hit",
                    startNanos, knowledgeList.size());
            return knowledgeList;
        } catch (IOException e) {
            recordKnowledgeRetrieval("knowledge_base", "error", startNanos, 0);
            log.warn("知识库检索失败，证据不可用");
            throw new IllegalStateException("医学知识检索暂不可用，证据不足", e);
        }
    }

    private void recordKnowledgeRetrieval(String source, String outcome, long startNanos, int resultCount) {
        if (agentMetrics == null) {
            return;
        }
        long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        agentMetrics.recordKnowledgeRetrieval(source, outcome, durationMs, resultCount);
    }

    private HealthKnowledge toHealthKnowledge(KbSearchResult result) {
        return HealthKnowledge.builder()
                .topic(result.getTitle() != null && !result.getTitle().isBlank() ? result.getTitle() : "medical")
                .category(inferCategory(result))
                .title(result.getTitle())
                .content(result.getContent())
                .tags(result.getTags())
                .source(result.getSource())
                .metadata(result.getMetadata())
                .trustLevel(result.getTrustLevel())
                .hitReason(result.getHitReason())
                .score(result.getScore())
                .applicableScope(result.getApplicableScope())
                .build();
    }

    private String inferCategory(KbSearchResult result) {
        String joined = ((result.getTitle() != null ? result.getTitle() : "")
                + " "
                + (result.getTags() != null ? result.getTags() : "")
                + " "
                + (result.getContent() != null ? result.getContent() : ""))
                .toLowerCase(Locale.ROOT);
        if (joined.contains("运动") || joined.contains("exercise")) {
            return HealthKnowledge.CategoryEnum.EXERCISE.name();
        }
        if (joined.contains("药") || joined.contains("medication")) {
            return HealthKnowledge.CategoryEnum.MEDICATION.name();
        }
        if (joined.contains("饮食") || joined.contains("营养") || joined.contains("nutrition")) {
            return HealthKnowledge.CategoryEnum.NUTRITION.name();
        }
        if (joined.contains("生活方式") || joined.contains("作息") || joined.contains("lifestyle")) {
            return HealthKnowledge.CategoryEnum.LIFESTYLE.name();
        }
        return HealthKnowledge.CategoryEnum.DISEASE.name();
    }
}
