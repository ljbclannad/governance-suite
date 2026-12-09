package com.health.agent.service.tool;

import com.health.agent.client.KnowledgeBaseClient;
import com.health.agent.dto.kb.KbSearchResult;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.model.HealthKnowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

@Slf4j
@Service
@RequiredArgsConstructor
public class HealthKnowledgeService {
    private final KnowledgeBaseClient knowledgeBaseClient;
    private final AgentMetrics agentMetrics;

    public List<HealthKnowledge> getByTopic(String topic, int limit) {
        log.debug("查询健康知识: limit={}", limit);
        return searchKnowledgeBase(topic, limit, null, null, null, null);
    }

    public List<HealthKnowledge> getByCategory(String category, int limit) {
        log.info("查询健康知识: category={}, limit={}", category, limit);
        return searchKnowledgeBase(category, limit, null, null, null, null);
    }

    public List<HealthKnowledge> searchByKeyword(String keyword, int limit) {
        log.debug("搜索健康知识: limit={}", limit);
        return searchKnowledgeBase(keyword, limit, null, null, null, null);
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

    private List<HealthKnowledge> searchKnowledgeBase(
            String query, int limit, String retrievalProfile, String applicableScope, String trustLevel, List<String> sourceTypes) {
        if (query == null || query.isBlank()) return List.of();
        if (!knowledgeBaseClient.isEnabled()) throw new IllegalStateException("医学知识检索未配置，无法取得证据");
        long startNanos = System.nanoTime();
        try {
            List<HealthKnowledge> list = knowledgeBaseClient
                    .searchMedicalKnowledge(query, limit, retrievalProfile, applicableScope, trustLevel, sourceTypes)
                    .stream().map(this::toHealthKnowledge).toList();
            record("knowledge_base", list.isEmpty() ? "empty" : "hit", startNanos, list.size());
            return list;
        } catch (IOException e) {
            record("knowledge_base", "error", startNanos, 0);
            log.warn("知识库检索失败，证据不可用");
            throw new IllegalStateException("医学知识检索暂不可用，证据不足", e);
        }
    }

    private void record(String source, String outcome, long startNanos, int count) {
        if (agentMetrics == null) return;
        agentMetrics.recordKnowledgeRetrieval(source, outcome, Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L), count);
    }

    private HealthKnowledge toHealthKnowledge(KbSearchResult r) {
        return HealthKnowledge.builder()
                .topic(r.getTitle() != null && !r.getTitle().isBlank() ? r.getTitle() : "medical")
                .category(inferCategory(r)).title(r.getTitle()).content(r.getContent()).tags(r.getTags())
                .source(r.getSource()).metadata(r.getMetadata()).trustLevel(r.getTrustLevel())
                .hitReason(r.getHitReason()).score(r.getScore()).applicableScope(r.getApplicableScope()).build();
    }

    private String inferCategory(KbSearchResult r) {
        String joined = ("%s %s %s".formatted(
                r.getTitle() != null ? r.getTitle() : "",
                r.getTags() != null ? r.getTags() : "",
                r.getContent() != null ? r.getContent() : "")).toLowerCase(Locale.ROOT);
        if (joined.contains("运动") || joined.contains("exercise")) return HealthKnowledge.CategoryEnum.EXERCISE.name();
        if (joined.contains("药") || joined.contains("medication")) return HealthKnowledge.CategoryEnum.MEDICATION.name();
        if (joined.contains("饮食") || joined.contains("营养") || joined.contains("nutrition")) return HealthKnowledge.CategoryEnum.NUTRITION.name();
        if (joined.contains("生活方式") || joined.contains("作息") || joined.contains("lifestyle")) return HealthKnowledge.CategoryEnum.LIFESTYLE.name();
        return HealthKnowledge.CategoryEnum.DISEASE.name();
    }
}
