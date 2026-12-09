package com.lx.governance.aichat.service;

import com.lx.governance.aichat.document.ChatHistoryDocument;
import com.lx.governance.aichat.repository.ChatHistorySearchRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.query.Criteria;
import org.springframework.data.elasticsearch.core.query.CriteriaQuery;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatHistorySearchService {
    private final ChatHistorySearchRepository searchRepository;
    private final ElasticsearchOperations elasticsearchOperations;

    public Page<ChatHistoryDocument> searchHistory(String customerId, String keyword, int page, int size) {
        log.info("搜索对话历史 - customerId: {}, keyword: {}", customerId, keyword);
        return searchRepository.findByCustomerIdAndUserMessageContainingOrCustomerIdAndAiResponseContaining(
                customerId, keyword, customerId, keyword, PageRequest.of(page, size));
    }

    public List<ChatHistoryDocument> findSimilarConversations(String customerId, String message, int limit) {
        log.info("查找相似对话 - customerId: {}, message: {}", customerId, message);
        try {
            CriteriaQuery query = new CriteriaQuery(new Criteria("customerId").is(customerId)
                    .and(new Criteria("userMessage").matches(message).or("aiResponse").matches(message)));
            query.setPageable(PageRequest.of(0, limit));
            return elasticsearchOperations.search(query, ChatHistoryDocument.class).stream()
                    .map(SearchHit::getContent).filter(item -> customerId.equals(item.getCustomerId())).toList();
        } catch (Exception e) {
            log.error("查找相似对话失败 - customerId: {}", customerId, e);
            return List.of();
        }
    }

    public void saveToEs(ChatHistoryDocument document) {
        try {
            searchRepository.save(document);
            log.debug("对话已同步到 ES - id: {}", document.getId());
        } catch (Exception e) {
            log.error("保存对话到 ES 失败 - id: {}", document.getId(), e);
            throw e;
        }
    }
}
