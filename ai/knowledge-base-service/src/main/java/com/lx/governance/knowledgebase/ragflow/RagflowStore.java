package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.lx.governance.knowledgebase.dto.CreateKnowledgeBaseRequest;
import com.lx.governance.knowledgebase.dto.DocumentGovernanceUpdateRequest;
import com.lx.governance.knowledgebase.dto.UploadDocumentRequest;
import com.lx.governance.knowledgebase.entity.KnowledgeBase;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import com.lx.governance.knowledgebase.entity.KnowledgeDocumentChunk;
import java.time.LocalDate;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 所有本地写入在短事务中执行；以知识库行锁协调单实例内的并发治理与任务完成。 */
@Repository
public class RagflowStore {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;

    public RagflowStore(JdbcTemplate db, PlatformTransactionManager manager) {
        this.db = db;
        this.transactions = new TransactionTemplate(manager);
    }

    public KnowledgeBase create(CreateKnowledgeBaseRequest request) {
        if (request.getRequestKey() == null || request.getRequestKey().isBlank())
            throw new IllegalArgumentException("requestKey 不能为空");
        return tx(() -> {
            String kbId = "kb_" + UUID.randomUUID().toString().replace("-", "");
            db.update("""
                    INSERT INTO knowledge_base(kb_id,request_key,name,description,status,sync_status,created_by)
                    VALUES(?,?,?,?,'ACTIVE','PENDING',?) ON DUPLICATE KEY UPDATE request_key=request_key
                    """, kbId, request.getRequestKey(), request.getName(), request.getDescription(), request.getCreatedBy());
            KnowledgeBase kb = one(KnowledgeBase.class, "SELECT * FROM knowledge_base WHERE request_key=? FOR UPDATE", request.getRequestKey());
            if (!Objects.equals(kb.getName(), request.getName()) || !Objects.equals(kb.getDescription(), request.getDescription()))
                throw new IllegalArgumentException("相同 requestKey 的建库内容不一致");
            if ("DELETED".equals(kb.getStatus())) throw new IllegalArgumentException("该建库请求对应的知识库已删除");
            enqueue(kb.getKbId(), "", 0, "CREATE", null);
            return kb;
        });
    }

    public KnowledgeBase kb(String kbId) { return one(KnowledgeBase.class, "SELECT * FROM knowledge_base WHERE kb_id=?", kbId); }
    public KnowledgeDocument document(String docId) { return one(KnowledgeDocument.class, "SELECT * FROM knowledge_document WHERE doc_id=?", docId); }
    public List<KnowledgeDocument> documents(String kbId) {
        return rows(KnowledgeDocument.class, "SELECT * FROM knowledge_document WHERE kb_id=? ORDER BY id", kbId);
    }
    public List<KnowledgeDocumentChunk> chunks(String docId) {
        return rows(KnowledgeDocumentChunk.class, """
                SELECT c.* FROM knowledge_document_chunk c JOIN knowledge_document d ON d.doc_id=c.doc_id
                WHERE d.doc_id=? AND c.index_revision=d.index_revision AND d.index_revision=d.revision
                AND d.status<>'DELETED' ORDER BY c.chunk_index
                """, docId);
    }
    public List<SyncJob> jobs(String kbId) { return rows(SyncJob.class, "SELECT * FROM knowledge_sync_job WHERE kb_id=? ORDER BY id", kbId); }
    public boolean pending(long jobId) {
        return db.queryForObject("SELECT COUNT(*) FROM knowledge_sync_job WHERE id=? AND status='PENDING'", Integer.class, jobId) == 1;
    }
    public List<SyncJob> dueJobs() {
        return rows(SyncJob.class, "SELECT * FROM knowledge_sync_job WHERE status='PENDING' AND next_run<=CURRENT_TIMESTAMP ORDER BY id LIMIT 10");
    }

    public KnowledgeDocument register(String kbId, String docId, UploadDocumentRequest request,
                                      String fileName, String type, long size, String path, String hash) {
        request.setSourceMetadata(SourceMetadata.canonical(request.getSourceMetadata()));
        request.setTags(SourceMetadata.tags(request.getTags(), request.getSourceMetadata()));
        return tx(() -> {
            KnowledgeBase kb = lock(kbId);
            if (!"ACTIVE".equals(kb.getStatus()) || !"READY".equals(kb.getSyncStatus()))
                throw new IllegalArgumentException("知识库未就绪");
            KnowledgeDocument existing = document(docId);
            if (existing != null) {
                if ("DELETED".equals(existing.getStatus())) throw new IllegalArgumentException("相同内容已删除，不能重复上传复活");
                if (!Objects.equals(existing.getTitle(), request.getTitle()) || !Objects.equals(existing.getSource(), request.getSource())
                        || !Objects.equals(safeTags(existing.getTags()), safeTags(request.getTags()))
                        || !Objects.equals(existing.getBusinessDomain(), request.getBusinessDomain())
                        || !Objects.equals(existing.getApplicableScope(), request.getApplicableScope())
                        || !Objects.equals(existing.getTrustLevel(), request.getTrustLevel())
                        || !SourceMetadata.parse(existing.getSourceMetadata()).equals(SourceMetadata.parse(request.getSourceMetadata())))
                    throw new IllegalArgumentException("相同文档内容的来源信息不一致，请核对上传参数；审核、版本和日期修改请使用治理接口");
                return existing;
            }
            db.update("""
                    INSERT INTO knowledge_document(kb_id,doc_id,title,tags,business_domain,source,applicable_scope,trust_level,
                    file_name,file_type,file_size,file_path,content_hash,status,is_active,is_archived,
                    revision,index_revision,review_status,invalidated,processing_stage,processing_progress,created_by,source_metadata)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'UPLOADED',0,0,1,0,'pending',0,'PENDING',0,?,?)
                    """, kbId, docId, request.getTitle(), safeTags(request.getTags()), request.getBusinessDomain(), request.getSource(),
                    request.getApplicableScope(), request.getTrustLevel(), fileName, type, size, path, hash, request.getCreatedBy(), request.getSourceMetadata());
            enqueue(kbId, docId, 1, "INGEST", null);
            return document(docId);
        });
    }

    public KnowledgeDocument govern(String kbId, String docId, DocumentGovernanceUpdateRequest request, boolean invalidate) {
        return tx(() -> {
            lockActive(kbId);
            KnowledgeDocument doc = requireDocument(kbId, docId);
            if (!Objects.equals(doc.getRevision(), request.getExpectedRevision()))
                throw new IllegalArgumentException("expectedRevision 必须与当前文档修订一致，请刷新后重新核对");
            Map<String, String> tags = new LinkedHashMap<>();
            if (invalidate) {
                db.update("UPDATE knowledge_document SET invalidated=1,is_active=0 WHERE doc_id=?", docId);
                tags.put("invalidated", "true");
                put(tags, "invalid_reason", request.getInvalidReason());
                put(tags, "replacement_version", request.getReplacementVersion());
            } else {
                String review = request.getReviewStatus();
                if (!List.of("approved", "rejected", "pending").contains(review == null ? "" : review))
                    throw new IllegalArgumentException("reviewStatus 必须为 approved、rejected 或 pending");
                if (request.getReviewer() == null || request.getReviewer().isBlank()) throw new IllegalArgumentException("审核人不能为空");
                db.update("UPDATE knowledge_document SET review_status=? WHERE doc_id=?", review, docId);
                tags.put("review_status", review);
                put(tags, "reviewer", request.getReviewer());
                put(tags, "review_comment", request.getReviewComment());
            }
            validateDate(request.getPublishDate());
            validateExpiry(request.getExpiresAt());
            put(tags, "version", request.getVersion());
            put(tags, "publish_date", request.getPublishDate());
            put(tags, "expires_at", request.getExpiresAt());
            db.update("UPDATE knowledge_document SET tags=?,update_time=CURRENT_TIMESTAMP WHERE doc_id=?", mergeTags(doc.getTags(), tags), docId);
            db.update("INSERT INTO knowledge_governance_event(kb_id,doc_id,action,review_status,reviewer,revision) VALUES(?,?,?,?,?,?)",
                    kbId, docId, invalidate ? "invalidate" : "review", request.getReviewStatus(), request.getReviewer(), doc.getRevision());
            refresh(kbId, docId);
            return document(docId);
        });
    }

    public void archive(String kbId, String docId, boolean archived) {
        tx(() -> {
            lockActive(kbId);
            KnowledgeDocument doc = requireDocument(kbId, docId);
            if (!archived && (!"approved".equals(doc.getReviewStatus()) || Boolean.TRUE.equals(doc.getInvalidated())
                    || !Objects.equals(doc.getRevision(), doc.getIndexRevision())))
                throw new IllegalArgumentException("激活要求审核通过、索引就绪且未失效");
            db.update("UPDATE knowledge_document SET is_archived=?,update_time=CURRENT_TIMESTAMP WHERE doc_id=?", archived, docId);
            refresh(kbId, docId);
            return null;
        });
    }

    public void deleteDocument(String kbId, String docId) {
        tx(() -> {
            lock(kbId);
            KnowledgeDocument doc = document(docId);
            if (doc == null || !kbId.equals(doc.getKbId())) throw new IllegalArgumentException("文档不存在");
            if ("DELETED".equals(doc.getStatus())) return null;
            db.update("UPDATE knowledge_document SET status='DELETED',is_active=0,update_time=CURRENT_TIMESTAMP WHERE doc_id=?", docId);
            enqueue(kbId, docId, doc.getRevision(), "DELETE_DOC", doc.getRemoteDocumentId());
            counts(kbId);
            return null;
        });
    }

    public void deleteKb(String kbId) {
        tx(() -> {
            KnowledgeBase kb = lock(kbId);
            db.update("UPDATE knowledge_base SET status='DELETED' WHERE kb_id=?", kbId);
            db.update("UPDATE knowledge_document SET status='DELETED',is_active=0 WHERE kb_id=?", kbId);
            enqueue(kbId, "", 0, "DELETE_KB", kb.getDatasetId());
            counts(kbId);
            return null;
        });
    }

    public KnowledgeDocument reprocess(String kbId, String docId) {
        return tx(() -> {
            lockActive(kbId);
            KnowledgeDocument doc = requireDocument(kbId, docId);
            SyncJob job = one(SyncJob.class, "SELECT * FROM knowledge_sync_job WHERE doc_id=? AND revision=? AND operation='INGEST'", docId, doc.getRevision());
            if (job != null && !"DONE".equals(job.getStatus())) {
                if (!"ATTENTION".equals(job.getStatus()) || job.getRemoteId() == null)
                    throw new IllegalArgumentException("任务仍在执行或上传结果不确定，请先核对同步任务");
                // 已停止且远端身份明确的失败任务可由重新处理替换；运行中任务和未知上传结果不能跳过。
                done(job);
            }
            if (doc.getRemoteDocumentId() != null) enqueue(kbId, docId, doc.getRevision(), "DELETE_DOC", doc.getRemoteDocumentId());
            db.update("UPDATE knowledge_document SET tags=? WHERE doc_id=?", safeTags(doc.getTags()), docId);
            db.update("""
                    UPDATE knowledge_document SET revision=revision+1,index_revision=0,remote_document_id=NULL,
                    review_status='pending',is_active=0,chunk_count=0,status='UPLOADED',processing_stage='PENDING',
                    processing_progress=0,error_message=NULL,last_error_stage=NULL,process_start_time=NULL,
                    process_end_time=NULL,update_time=CURRENT_TIMESTAMP WHERE doc_id=?
                    """, docId);
            db.update("DELETE FROM knowledge_document_parse_result WHERE doc_id=?", docId);
            enqueue(kbId, docId, doc.getRevision() + 1, "INGEST", null);
            counts(kbId);
            return document(docId);
        });
    }

    public void retry(String kbId, long jobId, boolean confirmRemoteAbsent) {
        tx(() -> {
            lock(kbId);
            SyncJob job = one(SyncJob.class, "SELECT * FROM knowledge_sync_job WHERE id=? AND kb_id=?", jobId, kbId);
            if (job == null || !"ATTENTION".equals(job.getStatus())) throw new IllegalArgumentException("任务不处于待处理状态");
            if (confirmRemoteAbsent && !List.of("CREATE_SENT", "UPLOAD_SENT", "PARSE_SENT").contains(job.getPhase()))
                throw new IllegalArgumentException("该阶段不支持确认远端未执行");
            if (confirmRemoteAbsent && "INGEST".equals(job.getOperation()) && !current(job)) {
                // 操作者确认远端未执行后，撤销目标的任务可结束，绝不重新上传。
                if (job.getRemoteId() == null) done(job); else discard(job);
                return null;
            }
            String phase = confirmRemoteAbsent ? ("PARSE_SENT".equals(job.getPhase()) ? "UPLOADED" : "PENDING") : job.getPhase();
            db.update("UPDATE knowledge_sync_job SET status='PENDING',phase=?,attempts=0,error_code=NULL,next_run=CURRENT_TIMESTAMP,created_at=CURRENT_TIMESTAMP WHERE id=?", phase, jobId);
            if ("INGEST".equals(job.getOperation())) db.update("UPDATE knowledge_document SET processing_stage=?,error_message=NULL,last_retry_time=CURRENT_TIMESTAMP WHERE doc_id=? AND revision=? AND status<>'DELETED'",
                    phase, job.getDocId(), job.getRevision());
            return null;
        });
    }

    public void phase(SyncJob job, String phase) {
        tx(() -> {
            lock(job.getKbId());
            db.update("UPDATE knowledge_sync_job SET phase=?,attempts=0,error_code=NULL WHERE id=?", phase, job.getId());
            if ("INGEST".equals(job.getOperation())) db.update("UPDATE knowledge_document SET processing_stage=?,error_message=NULL WHERE doc_id=? AND revision=? AND status<>'DELETED'",
                    phase, job.getDocId(), job.getRevision());
            return null;
        });
        job.setPhase(phase);
        job.setAttempts(0);
    }
    public void defer(SyncJob job) {
        db.update("UPDATE knowledge_sync_job SET next_run=? WHERE id=?", LocalDateTime.now().plusSeconds(5), job.getId());
    }
    public void fail(SyncJob job, String code, boolean retry) {
        tx(() -> {
            lock(job.getKbId());
            db.update("UPDATE knowledge_sync_job SET status=?,attempts=attempts+1,error_code=?,next_run=? WHERE id=?",
                    retry ? "PENDING" : "ATTENTION", code, LocalDateTime.now().plusSeconds(10), job.getId());
            if ("CREATE".equals(job.getOperation())) db.update("UPDATE knowledge_base SET sync_status=?,sync_error=? WHERE kb_id=?",
                    retry ? "PENDING" : "ATTENTION", code, job.getKbId());
            if ("INGEST".equals(job.getOperation())) db.update("""
                    UPDATE knowledge_document SET processing_stage=?,error_message=?,last_error_stage=?,retry_count=retry_count+1
                    WHERE doc_id=? AND revision=? AND status<>'DELETED'
                    """, retry ? job.getPhase() : "ATTENTION", code, job.getPhase(), job.getDocId(), job.getRevision());
            return null;
        });
    }
    public void done(SyncJob job) { db.update("UPDATE knowledge_sync_job SET status='DONE',error_code=NULL WHERE id=?", job.getId()); }

    public void bindDataset(SyncJob job, String remoteId) {
        tx(() -> {
            lock(job.getKbId());
            db.update("UPDATE knowledge_base SET dataset_id=?,sync_status='READY',sync_error=NULL WHERE kb_id=?", remoteId, job.getKbId());
            db.update("UPDATE knowledge_sync_job SET remote_id=? WHERE id=?", remoteId, job.getId());
            done(job);
            return null;
        });
    }
    public void bindDocument(SyncJob job, String remoteId) {
        tx(() -> {
            lock(job.getKbId());
            db.update("UPDATE knowledge_sync_job SET remote_id=?,phase='UPLOADED',attempts=0 WHERE id=?", remoteId, job.getId());
            db.update("UPDATE knowledge_document SET remote_document_id=?,status='PROCESSING',processing_stage='UPLOADED',process_start_time=CURRENT_TIMESTAMP WHERE doc_id=? AND revision=? AND status<>'DELETED'",
                    remoteId, job.getDocId(), job.getRevision());
            return null;
        });
        job.setRemoteId(remoteId);
        job.setPhase("UPLOADED");
    }

    public boolean current(SyncJob job) {
        KnowledgeBase kb = kb(job.getKbId());
        KnowledgeDocument doc = document(job.getDocId());
        return kb != null && "ACTIVE".equals(kb.getStatus()) && doc != null && !"DELETED".equals(doc.getStatus())
                && Objects.equals(doc.getRevision(), job.getRevision());
    }
    public void discard(SyncJob job) {
        tx(() -> {
            lock(job.getKbId());
            if (job.getRemoteId() != null) enqueue(job.getKbId(), job.getDocId(), job.getRevision(), "DELETE_DOC", job.getRemoteId());
            done(job);
            return null;
        });
    }

    public void completeIndex(SyncJob job, List<JsonNode> chunks) {
        tx(() -> {
            lock(job.getKbId());
            if (!current(job)) { discard(job); return null; }
            KnowledgeDocument doc = document(job.getDocId());
            db.update("DELETE FROM knowledge_document_chunk WHERE doc_id=? AND index_revision=?", job.getDocId(), job.getRevision());
            int index = 0;
            for (JsonNode chunk : chunks) {
                String remoteChunk = RagflowClient.requiredText(chunk, "id");
                String content = RagflowClient.requiredText(chunk, "content");
                if (!job.getRemoteId().equals(chunk.path("document_id").asText())) throw new RagflowException("CROSS_DOCUMENT_CHUNK", false);
                String localId = job.getDocId() + "_" + job.getRevision() + "_" + index;
                db.update("""
                        INSERT INTO knowledge_document_chunk(chunk_id,kb_id,doc_id,chunk_index,title,tags,business_domain,
                        source,applicable_scope,trust_level,content,remote_chunk_id,index_revision,positions)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """, localId, doc.getKbId(), doc.getDocId(), index++, doc.getTitle(), doc.getTags(), doc.getBusinessDomain(),
                        doc.getSource(), doc.getApplicableScope(), doc.getTrustLevel(), content, remoteChunk, job.getRevision(),
                        chunk.path("positions").isMissingNode() ? null : chunk.path("positions").toString());
            }
            if (index == 0) throw new RagflowException("EMPTY_PARSED_DOCUMENT", false);
            db.update("""
                    UPDATE knowledge_document SET index_revision=revision,chunk_count=?,processing_stage='READY',processing_progress=100,
                    process_end_time=CURRENT_TIMESTAMP,error_message=NULL,last_error_stage=NULL WHERE doc_id=?
                    """, index, doc.getDocId());
            db.update("DELETE FROM knowledge_document_parse_result WHERE doc_id=?", doc.getDocId());
            db.update("INSERT INTO knowledge_document_parse_result(doc_id,index_revision,parse_status,processed_at) VALUES(?,?,'SUCCESS',CURRENT_TIMESTAMP)", doc.getDocId(), job.getRevision());
            refresh(job.getKbId(), job.getDocId());
            done(job);
            return null;
        });
    }

    public List<KnowledgeDocumentChunk> searchChunks(String kbId, List<String> ids) {
        if (ids.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        ArrayList<Object> args = new ArrayList<>();
        args.add(kbId);
        args.addAll(ids);
        return rows(KnowledgeDocumentChunk.class, "SELECT c.* FROM knowledge_document_chunk c JOIN knowledge_document d ON d.doc_id=c.doc_id "
                + "WHERE c.kb_id=? AND d.is_active=1 AND d.is_archived=0 AND d.invalidated=0 AND d.review_status='approved' AND d.status='ACTIVE' "
                + "AND c.index_revision=d.revision AND d.index_revision=d.revision AND c.remote_chunk_id IN (" + placeholders + ")", args.toArray());
    }

    public void finishDatasetDeletion(SyncJob job) {
        tx(() -> {
            lock(job.getKbId());
            db.update("UPDATE knowledge_base SET sync_status='DELETED_REMOTE' WHERE kb_id=?", job.getKbId());
            db.update("UPDATE knowledge_sync_job SET status='DONE' WHERE kb_id=?", job.getKbId());
            return null;
        });
    }

    private void refresh(String kbId, String docId) {
        KnowledgeDocument doc = document(docId);
        if ("DELETED".equals(doc.getStatus())) return;
        boolean ready = Objects.equals(doc.getRevision(), doc.getIndexRevision()) && doc.getChunkCount() > 0;
        boolean active = ready && "approved".equals(doc.getReviewStatus()) && !Boolean.TRUE.equals(doc.getInvalidated()) && !Boolean.TRUE.equals(doc.getIsArchived());
        String status = Boolean.TRUE.equals(doc.getIsArchived()) ? "ARCHIVED" : active ? "ACTIVE" : ready ? "READY" : doc.getStatus();
        db.update("UPDATE knowledge_document SET is_active=?,status=?,update_time=CURRENT_TIMESTAMP WHERE doc_id=?", active, status, docId);
        counts(kbId);
    }
    private void counts(String kbId) {
        db.update("""
                UPDATE knowledge_base SET document_count=(SELECT COUNT(*) FROM knowledge_document WHERE kb_id=? AND is_active=1),
                chunk_count=(SELECT COALESCE(SUM(chunk_count),0) FROM knowledge_document WHERE kb_id=? AND is_active=1) WHERE kb_id=?
                """, kbId, kbId, kbId);
    }
    private void enqueue(String kbId, String docId, long revision, String operation, String remoteId) {
        db.update("""
                INSERT INTO knowledge_sync_job(kb_id,doc_id,revision,operation,remote_id) VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE remote_id=COALESCE(remote_id,VALUES(remote_id))
                """, kbId, docId, revision, operation, remoteId);
    }
    private KnowledgeBase lock(String kbId) {
        KnowledgeBase kb = one(KnowledgeBase.class, "SELECT * FROM knowledge_base WHERE kb_id=? FOR UPDATE", kbId);
        if (kb == null) throw new IllegalArgumentException("知识库不存在");
        return kb;
    }
    private void lockActive(String kbId) {
        if (!"ACTIVE".equals(lock(kbId).getStatus())) throw new IllegalArgumentException("知识库已删除");
    }
    private KnowledgeDocument requireDocument(String kbId, String docId) {
        KnowledgeDocument doc = document(docId);
        if (doc == null || !kbId.equals(doc.getKbId()) || "DELETED".equals(doc.getStatus())) throw new IllegalArgumentException("文档不存在");
        return doc;
    }
    private <T> T tx(Supplier<T> work) { return transactions.execute(status -> work.get()); }
    private <T> List<T> rows(Class<T> type, String sql, Object... args) { return db.query(sql, BeanPropertyRowMapper.newInstance(type), args); }
    private <T> T one(Class<T> type, String sql, Object... args) { return rows(type, sql, args).stream().findFirst().orElse(null); }
    public static Map<String, String> tags(String raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (raw != null) Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isBlank()).forEach(s -> {
            int colon = s.indexOf(':');
            result.put(colon > 0 ? s.substring(0, colon) : s, colon > 0 ? s.substring(colon + 1) : "");
        });
        return result;
    }
    public static String safeTags(String raw) {
        // 上传不能自报审核通过；审核信息只由治理接口写入。
        return Arrays.stream((raw == null ? "" : raw).split(",")).map(String::trim)
                .filter(s -> !s.startsWith("review_") && !s.startsWith("invalidated:") && !s.isBlank())
                .reduce((a, b) -> a + "," + b).orElse("");
    }
    private static void put(Map<String, String> tags, String key, String value) { if (value != null && !value.isBlank()) tags.put(key, value); }
    static String mergeTags(String raw, Map<String, String> updates) {
        List<String> merged = new ArrayList<>();
        if (raw != null) for (String tag : raw.split(",")) {
            String key = tag.contains(":") ? tag.substring(0, tag.indexOf(':')) : tag;
            if (!updates.containsKey(key.trim()) && !tag.isBlank()) merged.add(tag.trim());
        }
        updates.forEach((key, value) -> merged.add(key + ":" + value));
        return String.join(",", merged);
    }

    private static void validateDate(String value) {
        try { if (value != null && !value.isBlank()) LocalDate.parse(value); }
        catch (DateTimeException e) { throw new IllegalArgumentException("日期必须为有效的 yyyy-MM-dd"); }
    }
    private static void validateExpiry(String value) {
        try { if (value != null && !value.isBlank()) {
            if (value.length() == 10) LocalDate.parse(value); else LocalDateTime.parse(value);
        } } catch (DateTimeException e) { throw new IllegalArgumentException("到期时间必须为有效日期或本地日期时间"); }
    }
}
