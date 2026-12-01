package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.dto.DocumentGovernanceUpdateRequest;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import com.lx.governance.knowledgebase.ragflow.RagflowStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class MedicalDocumentGovernanceService {
    private final RagflowStore store;
    public KnowledgeDocument reviewDocument(String kbId, String docId, DocumentGovernanceUpdateRequest request) {
        return store.govern(kbId, docId, request, false);
    }
    public KnowledgeDocument invalidateDocument(String kbId, String docId, DocumentGovernanceUpdateRequest request) {
        return store.govern(kbId, docId, request, true);
    }
}
