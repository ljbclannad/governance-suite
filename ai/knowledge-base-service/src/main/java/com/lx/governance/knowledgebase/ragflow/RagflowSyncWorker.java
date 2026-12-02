package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.lx.governance.knowledgebase.entity.KnowledgeBase;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class RagflowSyncWorker {
    private final RagflowStore store;
    private final RagflowClient client;
    private final RagflowProperties properties;

    @Scheduled(fixedDelayString = "${knowledge-base.ragflow.poll-interval-ms:5000}")
    public synchronized void poll() {
        if (!properties.isWorkerEnabled()) return;
        for (SyncJob job : store.dueJobs()) {
            if (!store.pending(job.getId())) continue;
            try { execute(job); }
            catch (RagflowException e) {
                boolean retry = e.retryable() && job.getAttempts() + 1 < properties.getMaxAttempts();
                store.fail(job, e.code(), retry);
                log.warn("RAGFlow 同步任务未完成: jobId={}, operation={}, code={}, retry={}", job.getId(), job.getOperation(), e.code(), retry);
            } catch (Exception e) {
                store.fail(job, "LOCAL_PROCESSING_ERROR", false);
                log.error("RAGFlow 同步任务本地处理失败: jobId={}, errorType={}", job.getId(), e.getClass().getSimpleName());
            }
        }
    }

    void execute(SyncJob job) {
        KnowledgeBase kb = store.kb(job.getKbId());
        switch (job.getOperation()) {
            case "CREATE" -> create(job, kb);
            case "INGEST" -> ingest(job, kb);
            case "DELETE_DOC" -> deleteDocument(job, kb);
            case "DELETE_KB" -> deleteDataset(job, kb);
            default -> throw new RagflowException("UNKNOWN_OPERATION", false);
        }
    }

    private void create(SyncJob job, KnowledgeBase kb) {
        if (kb.getDatasetId() != null) { store.done(job); return; }
        String remote = client.findDataset(kb.getKbId());
        if (remote == null) {
            if (!"PENDING".equals(job.getPhase())) throw new RagflowException("CREATE_RESULT_UNCERTAIN", false);
            if ("DELETED".equals(kb.getStatus())) { store.done(job); return; }
            client.validateDatasetConfiguration();
            store.phase(job, "CREATE_SENT");
            remote = client.createDataset(kb.getKbId());
        }
        store.bindDataset(job, remote);
    }

    private void ingest(SyncJob job, KnowledgeBase kb) {
        KnowledgeDocument doc = store.document(job.getDocId());
        if ("PENDING".equals(job.getPhase()) || "UPLOAD_SENT".equals(job.getPhase())) {
            if ("PENDING".equals(job.getPhase()) && !store.current(job)) { store.done(job); return; }
            String name = doc.getDocId() + "-r" + job.getRevision() + "." + doc.getFileType();
            String remote = client.findDocument(kb.getDatasetId(), name);
            if (remote == null) {
                if ("UPLOAD_SENT".equals(job.getPhase())) throw new RagflowException("UPLOAD_RESULT_UNCERTAIN", false);
                if (doc.getFilePath() == null || !Files.isRegularFile(Path.of(doc.getFilePath()))
                        || !Files.isReadable(Path.of(doc.getFilePath())))
                    throw new RagflowException("SOURCE_FILE_UNAVAILABLE", false);
                store.phase(job, "UPLOAD_SENT");
                remote = client.upload(kb.getDatasetId(), name, Path.of(doc.getFilePath()));
            }
            store.bindDocument(job, remote);
        }
        if (!store.current(job)) { store.discard(job); return; }
        if (LocalDateTime.now().isAfter(job.getCreatedAt().plus(properties.getParseTimeout())))
            throw new RagflowException("PARSE_DEADLINE_EXCEEDED", false);
        SourceMetadata sourceSnapshot = SourceMetadata.parse(doc.getSourceMetadata());
        if ("UPLOADED".equals(job.getPhase()) && !sourceSnapshot.isEmpty()) {
            // 固定远端文档上的幂等覆盖；超时重试不会重复上传或越过元数据失败继续发布。
            client.updateSourceMetadata(kb.getDatasetId(), job.getRemoteId(), sourceSnapshot.toMap());
        }
        JsonNode remote = client.document(kb.getDatasetId(), job.getRemoteId());
        String run = remote.path("ingestion_status").asText();
        if (!List.of("UNSTART", "CREATED", "SCHEDULED", "RUNNING", "STOPPING", "COMPLETED", "FAILED", "STOPPED").contains(run))
            throw new RagflowException("UNKNOWN_PARSE_STATUS", false);
        if ("FAILED".equals(run) || "STOPPED".equals(run))
            throw new RagflowException("PARSE_FAILED_OR_CANCELLED", false);
        if ("COMPLETED".equals(run)) {
            List<JsonNode> chunks = client.chunks(kb.getDatasetId(), job.getRemoteId());
            if (!remote.has("chunk_count") || remote.path("chunk_count").asInt() != chunks.size())
                throw new RagflowException("CHUNK_COUNT_MISMATCH", true);
            store.completeIndex(job, chunks);
            log.info("RAGFlow 索引同步完成: jobId={}, chunkCount={}", job.getId(), chunks.size());
            return;
        }
        boolean inProgress = List.of("CREATED", "SCHEDULED", "RUNNING", "STOPPING").contains(run);
        if ("UPLOADED".equals(job.getPhase()) && inProgress) {
            store.phase(job, "PARSING");
        } else if ("UPLOADED".equals(job.getPhase())) {
            store.phase(job, "PARSE_SENT");
            client.parse(kb.getDatasetId(), job.getRemoteId());
            store.phase(job, "PARSING");
        } else if ("PARSE_SENT".equals(job.getPhase())) {
            if (!inProgress) throw new RagflowException("PARSE_RESULT_UNCERTAIN", false);
            store.phase(job, "PARSING");
        }
        store.defer(job);
    }

    private void deleteDocument(SyncJob job, KnowledgeBase kb) {
        if (job.getRemoteId() == null) {
            SyncJob ingest = store.jobs(kb.getKbId()).stream().filter(j -> "INGEST".equals(j.getOperation())
                    && j.getDocId().equals(job.getDocId()) && j.getRevision().equals(job.getRevision())).findFirst().orElse(null);
            if (ingest != null && ingest.getRemoteId() != null) job.setRemoteId(ingest.getRemoteId());
            else if (ingest != null && !"DONE".equals(ingest.getStatus())) { store.defer(job); return; }
        }
        if (job.getRemoteId() != null && !"DELETED_REMOTE".equals(kb.getSyncStatus()))
            client.deleteDocument(kb.getDatasetId(), job.getRemoteId());
        store.done(job);
    }

    private void deleteDataset(SyncJob job, KnowledgeBase kb) {
        SyncJob creation = store.jobs(kb.getKbId()).stream().filter(j -> "CREATE".equals(j.getOperation())).findFirst().orElse(null);
        if (creation != null && !"DONE".equals(creation.getStatus())) { store.defer(job); return; }
        if (kb.getDatasetId() != null) client.deleteDataset(kb.getDatasetId());
        store.finishDatasetDeletion(job);
    }
}
