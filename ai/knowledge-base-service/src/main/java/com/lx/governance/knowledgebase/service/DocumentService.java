package com.lx.governance.knowledgebase.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import com.lx.governance.knowledgebase.mapper.KnowledgeDocumentMapper;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 管理端和导入去重的只读查询；发布、删除与任务写入统一由 RagflowStore 执行。 */
@Service
@RequiredArgsConstructor
public class DocumentService {
    private final KnowledgeDocumentMapper documentMapper;

    public KnowledgeDocument getByDocId(String docId) {
        LambdaQueryWrapper<KnowledgeDocument> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocument::getDocId, docId);
        return documentMapper.selectOne(wrapper);
    }

    public List<KnowledgeDocument> listByKbId(String kbId) {
        LambdaQueryWrapper<KnowledgeDocument> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocument::getKbId, kbId);
        wrapper.orderByDesc(KnowledgeDocument::getUploadTime);
        return documentMapper.selectList(wrapper);
    }

    public KnowledgeDocument findActiveByContentHash(String kbId, String contentHash) {
        LambdaQueryWrapper<KnowledgeDocument> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocument::getKbId, kbId);
        wrapper.eq(KnowledgeDocument::getContentHash, contentHash);
        wrapper.eq(KnowledgeDocument::getIsActive, true);
        wrapper.eq(KnowledgeDocument::getIsArchived, false);
        wrapper.ne(KnowledgeDocument::getStatus, "ARCHIVED");
        wrapper.last("LIMIT 1");
        return documentMapper.selectOne(wrapper);
    }

    public KnowledgeDocument findLatestBySourceAndFileName(String kbId, String source, String fileName) {
        LambdaQueryWrapper<KnowledgeDocument> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocument::getKbId, kbId);
        wrapper.eq(KnowledgeDocument::getSource, source);
        wrapper.eq(KnowledgeDocument::getFileName, fileName);
        wrapper.ne(KnowledgeDocument::getStatus, "DELETED");
        wrapper.orderByDesc(KnowledgeDocument::getUpdateTime);
        wrapper.last("LIMIT 1");
        return documentMapper.selectOne(wrapper);
    }

    public List<KnowledgeDocument> listActiveByKbId(String kbId, String excludeDocId, int limit) {
        LambdaQueryWrapper<KnowledgeDocument> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocument::getKbId, kbId);
        wrapper.eq(KnowledgeDocument::getIsActive, true);
        wrapper.eq(KnowledgeDocument::getIsArchived, false);
        wrapper.eq(KnowledgeDocument::getStatus, "ACTIVE");
        if (excludeDocId != null && !excludeDocId.isBlank()) {
            wrapper.ne(KnowledgeDocument::getDocId, excludeDocId);
        }
        wrapper.orderByDesc(KnowledgeDocument::getUpdateTime);
        wrapper.last("LIMIT " + limit);
        return documentMapper.selectList(wrapper);
    }
}
