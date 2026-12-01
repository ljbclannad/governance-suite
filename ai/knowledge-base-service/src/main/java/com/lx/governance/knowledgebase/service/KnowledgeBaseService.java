package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.dto.CreateKnowledgeBaseRequest;
import com.lx.governance.knowledgebase.entity.KnowledgeBase;
import com.lx.governance.knowledgebase.ragflow.RagflowStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class KnowledgeBaseService {
    private final RagflowStore store;

    public KnowledgeBase createKnowledgeBase(CreateKnowledgeBaseRequest request) { return store.create(request); }

    public KnowledgeBase getByKbId(String kbId) {
        KnowledgeBase kb = store.kb(kbId);
        return kb == null || "DELETED".equals(kb.getStatus()) ? null : kb;
    }

    public void deleteKnowledgeBase(String kbId) { store.deleteKb(kbId); }
}
