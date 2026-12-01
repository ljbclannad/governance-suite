package com.lx.governance.knowledgebase.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lx.governance.knowledgebase.entity.KnowledgeDocumentParseResult;
import com.lx.governance.knowledgebase.mapper.KnowledgeDocumentParseResultMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 当前处理修订的完成记录；写入与片段同步事务一致。 */
@Service
@RequiredArgsConstructor
public class DocumentParseResultService {
    private final KnowledgeDocumentParseResultMapper parseResultMapper;

    public KnowledgeDocumentParseResult getByDocId(String docId) {
        LambdaQueryWrapper<KnowledgeDocumentParseResult> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeDocumentParseResult::getDocId, docId);
        return parseResultMapper.selectOne(wrapper);
    }

}
