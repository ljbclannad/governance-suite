package com.lx.governance.knowledgebase.controller;

import com.lx.governance.common.api.ApiResponse;
import com.lx.governance.knowledgebase.dto.CreateKnowledgeBaseRequest;
import com.lx.governance.knowledgebase.dto.KnowledgeBaseResponse;
import com.lx.governance.knowledgebase.entity.KnowledgeBase;
import com.lx.governance.knowledgebase.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import com.lx.governance.knowledgebase.ragflow.RagflowStore;
import com.lx.governance.knowledgebase.ragflow.SyncJob;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/**
 * 知识库管理控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/kb")
@RequiredArgsConstructor
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final RagflowStore store;

    /**
     * 创建知识库
     */
    @PostMapping
    public ApiResponse<KnowledgeBaseResponse> createKnowledgeBase(
            @Validated @RequestBody CreateKnowledgeBaseRequest request) {

        log.info("创建知识库请求: {}", request.getName());

        KnowledgeBase kb = knowledgeBaseService.createKnowledgeBase(request);

        KnowledgeBaseResponse response = new KnowledgeBaseResponse();
        BeanUtils.copyProperties(kb, response);

        return ApiResponse.ok(response, null);
    }

    /**
     * 查询知识库详情
     */
    @GetMapping("/{kbId}")
    public ApiResponse<KnowledgeBaseResponse> getKnowledgeBase(@PathVariable String kbId) {
        log.info("查询知识库: {}", kbId);

        KnowledgeBase kb = knowledgeBaseService.getByKbId(kbId);
        if (kb == null) {
            return ApiResponse.fail("KB_NOT_FOUND", "知识库不存在", null);
        }

        KnowledgeBaseResponse response = new KnowledgeBaseResponse();
        BeanUtils.copyProperties(kb, response);

        return ApiResponse.ok(response, null);
    }

    /**
     * 删除知识库
     */
    @DeleteMapping("/{kbId}")
    public ApiResponse<Void> deleteKnowledgeBase(@PathVariable String kbId) {
        log.info("删除知识库: {}", kbId);

        knowledgeBaseService.deleteKnowledgeBase(kbId);
        return ApiResponse.ok(null, null);
    }
    @GetMapping("/{kbId}/sync-jobs")
    public ApiResponse<List<SyncJob>> syncJobs(@PathVariable String kbId) {
        return ApiResponse.ok(store.jobs(kbId), null);
    }

    @PostMapping("/{kbId}/sync-jobs/{jobId}/retry")
    public ApiResponse<Void> retry(@PathVariable String kbId, @PathVariable long jobId,
                                  @RequestParam(defaultValue = "false") boolean confirmRemoteAbsent) {
        store.retry(kbId, jobId, confirmRemoteAbsent);
        return ApiResponse.ok(null, null);
    }
}
