package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.entity.KnowledgeDocumentChunk;
import com.lx.governance.knowledgebase.ragflow.RagflowStore;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 只读取当前修订的 RAGFlow 片段快照，不提供本地召回或独立发布入口。 */
@Service
@RequiredArgsConstructor
public class DocumentChunkService {
    private final RagflowStore store;
    public List<KnowledgeDocumentChunk> listByDocId(String docId) { return store.chunks(docId); }
}
