package com.lx.governance.aichat.repository;
import com.lx.governance.aichat.document.ChatHistoryDocument;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.elasticsearch.repository.ElasticsearchRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
@Repository
public interface ChatHistorySearchRepository extends ElasticsearchRepository<ChatHistoryDocument, String> {
    Page<ChatHistoryDocument> findByCustomerIdAndUserMessageContainingOrCustomerIdAndAiResponseContaining(
            String customerId, String keyword1, String responseCustomerId, String keyword2, Pageable pageable);
    List<ChatHistoryDocument> findTop10ByCustomerIdOrderByCreateTimeDesc(String customerId);
}
