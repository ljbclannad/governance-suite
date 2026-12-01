package com.lx.governance.knowledgebase.ragflow;

import com.lx.governance.knowledgebase.dto.DocumentGovernanceUpdateRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RagflowLifecycleTest extends RagflowFixture {
    @ParameterizedTest
    @ValueSource(strings = {"CREATED", "SCHEDULED", "RUNNING", "STOPPING"})
    void acceptedIngestionIsPolledWithoutDuplicateParse(String state) throws Exception {
        register("doc1"); store.bindDocument(ingestJob("doc1"), "remote-doc1");
        store.phase(ingestJob("doc1"), "PARSE_SENT");
        RagflowClient client = mock(RagflowClient.class);
        when(client.document("dataset1", "remote-doc1"))
                .thenReturn(json.readTree("{\"ingestion_status\":\"" + state + "\"}"));
        new RagflowSyncWorker(store, client, new RagflowProperties()).execute(ingestJob("doc1"));
        assertEquals("PARSING", ingestJob("doc1").getPhase());
        assertEquals("PENDING", ingestJob("doc1").getStatus());
        verify(client, never()).parse(anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "STOPPED"})
    void failedOrStoppedIngestionCannotPublish(String state) throws Exception {
        register("doc1"); store.bindDocument(ingestJob("doc1"), "remote-doc1");
        RagflowClient client = mock(RagflowClient.class);
        when(client.document("dataset1", "remote-doc1"))
                .thenReturn(json.readTree("{\"ingestion_status\":\"" + state + "\"}"));
        new RagflowSyncWorker(store, client, new RagflowProperties()).poll();
        assertEquals("ATTENTION", ingestJob("doc1").getStatus());
        assertEquals("PARSE_FAILED_OR_CANCELLED", ingestJob("doc1").getErrorCode());
        assertFalse(store.document("doc1").getIsActive());
        verify(client, never()).parse(anyString(), anyString());
    }

    @Test void deployedIngestionStatusDrivesParseAndCompletesCurrentSnapshot() throws Exception {
        register("doc1"); store.bindDocument(ingestJob("doc1"), "remote-doc1");
        RagflowClient client = mock(RagflowClient.class);
        when(client.document("dataset1", "remote-doc1"))
                .thenReturn(json.readTree("{\"ingestion_status\":\"UNSTART\",\"chunk_count\":0}"))
                .thenReturn(json.readTree("{\"ingestion_status\":\"RUNNING\",\"chunk_count\":0}"))
                .thenReturn(json.readTree("{\"ingestion_status\":\"COMPLETED\",\"chunk_count\":1}"));
        when(client.chunks("dataset1", "remote-doc1")).thenReturn(List.of(chunk("remote-doc1", "c1", "合成正文")));
        RagflowSyncWorker worker = new RagflowSyncWorker(store, client, new RagflowProperties());
        worker.execute(ingestJob("doc1"));
        assertEquals("PARSING", ingestJob("doc1").getPhase());
        assertFalse(store.document("doc1").getIsActive());
        worker.execute(ingestJob("doc1"));
        assertEquals("PENDING", ingestJob("doc1").getStatus());
        worker.execute(ingestJob("doc1"));
        verify(client, times(1)).parse("dataset1", "remote-doc1");
        assertEquals("DONE", ingestJob("doc1").getStatus());
        assertEquals(1, store.document("doc1").getIndexRevision());
        assertFalse(store.document("doc1").getIsActive());
    }

    @Test void missingOrUnknownIngestionStatusNeverStartsParsing() throws Exception {
        register("doc1"); store.bindDocument(ingestJob("doc1"), "remote-doc1");
        RagflowClient client = mock(RagflowClient.class);
        RagflowSyncWorker worker = new RagflowSyncWorker(store, client, new RagflowProperties());
        for (String response : List.of("{}", "{\"ingestion_status\":\"UNKNOWN\"}")) {
            when(client.document("dataset1", "remote-doc1")).thenReturn(json.readTree(response));
            assertEquals("UNKNOWN_PARSE_STATUS", assertThrows(RagflowException.class,
                    () -> worker.execute(ingestJob("doc1"))).code());
        }
        verify(client, never()).parse(anyString(), anyString());
    }
    @Test void deletionIsIdempotentAndDoesNotCreateDuplicateCleanup() throws Exception {
        register("doc1"); ready("doc1"); review("doc1", "approved");
        store.deleteDocument(kbId, "doc1"); store.deleteDocument(kbId, "doc1");
        assertEquals(1, store.jobs(kbId).stream().filter(j -> "DELETE_DOC".equals(j.getOperation())).count());
        assertFalse(store.document("doc1").getIsActive());
    }

    @Test void datasetDeletionWaitsForUncertainCreationAndCancelsAllRemainingJobs() {
        String pendingKb = store.create(createRequest("pending-create")).getKbId();
        SyncJob creation = store.jobs(pendingKb).get(0);
        store.phase(creation, "CREATE_SENT"); store.fail(creation, "TIMEOUT", false);
        store.deleteKb(pendingKb);
        RagflowClient client = mock(RagflowClient.class);
        RagflowSyncWorker worker = new RagflowSyncWorker(store, client, new RagflowProperties());
        worker.poll(); verify(client, never()).deleteDataset(anyString());
        when(client.findDataset(pendingKb)).thenReturn("recovered-dataset");
        store.retry(pendingKb, creation.getId(), false);
        worker.poll();
        db.update("UPDATE knowledge_sync_job SET next_run=CURRENT_TIMESTAMP WHERE kb_id=?", pendingKb);
        worker.poll();
        verify(client).deleteDataset("recovered-dataset");
        assertEquals("DELETED_REMOTE", store.kb(pendingKb).getSyncStatus());
        assertTrue(store.jobs(pendingKb).stream().allMatch(j -> "DONE".equals(j.getStatus())));
    }

    @Test void missingEmbeddingConfigurationCanBeFixedAndRetriedWithoutAbsenceConfirmation() {
        String pendingKb = store.create(createRequest("missing-embedding")).getKbId();
        RagflowClient client = mock(RagflowClient.class);
        doThrow(new RagflowException("EMBEDDING_NOT_CONFIGURED", false)).when(client).validateDatasetConfiguration();
        RagflowSyncWorker worker = new RagflowSyncWorker(store, client, new RagflowProperties());
        worker.poll();
        SyncJob job = store.jobs(pendingKb).get(0);
        assertEquals("ATTENTION", job.getStatus()); assertEquals("PENDING", job.getPhase());
        verify(client, never()).createDataset(anyString());
        doNothing().when(client).validateDatasetConfiguration();
        when(client.createDataset(pendingKb)).thenReturn("configured-dataset");
        store.retry(pendingKb, job.getId(), false); worker.poll();
        assertEquals("READY", store.kb(pendingKb).getSyncStatus());
    }
    @Test void approvalForPreviousRevisionMustNotPublishNewRevision() throws Exception {
        register("doc1"); ready("doc1");
        DocumentGovernanceUpdateRequest stale = new DocumentGovernanceUpdateRequest();
        stale.setExpectedRevision(1L); stale.setReviewStatus("approved"); stale.setReviewer("reviewer");
        store.reprocess(kbId, "doc1"); ready("doc1");
        assertThrows(IllegalArgumentException.class, () -> store.govern(kbId, "doc1", stale, false));
        assertEquals("pending", store.document("doc1").getReviewStatus());
        assertFalse(store.document("doc1").getIsActive());
    }
    @Test void missingOriginalDoesNotBecomeUncertainRemoteUpload() {
        register("doc1"); RagflowClient client = mock(RagflowClient.class);
        new RagflowSyncWorker(store, client, new RagflowProperties()).poll();
        assertEquals("PENDING", ingestJob("doc1").getPhase());
        assertEquals("SOURCE_FILE_UNAVAILABLE", ingestJob("doc1").getErrorCode());
        verify(client, never()).upload(anyString(), anyString(), any());
    }
    @Test void parsingAndApprovalAreSeparateAndReplayDoesNotDoubleCount() throws Exception {
        register("doc1"); ready("doc1");
        assertFalse(store.document("doc1").getIsActive());
        assertEquals("READY", store.document("doc1").getStatus());
        review("doc1", "approved");
        assertTrue(store.document("doc1").getIsActive());
        ready("doc1");
        assertEquals(1, store.kb(kbId).getDocumentCount());
        assertEquals(1, store.kb(kbId).getChunkCount());
        assertEquals(1, store.chunks("doc1").size());
    }
    @Test void approvalBeforeParsingPublishesOnlyWhenSnapshotIsReady() throws Exception {
        register("doc1"); review("doc1", "approved");
        assertFalse(store.document("doc1").getIsActive());
        ready("doc1"); assertTrue(store.document("doc1").getIsActive());
    }
    @Test void invalidationDuringParsingCannotBeUndoneByTaskCompletion() throws Exception {
        register("doc1"); review("doc1", "approved");
        DocumentGovernanceUpdateRequest invalidation = new DocumentGovernanceUpdateRequest();
        invalidation.setExpectedRevision(1L);
        store.govern(kbId,"doc1",invalidation,true);
        ready("doc1");
        assertFalse(store.document("doc1").getIsActive());
        assertThrows(IllegalArgumentException.class, () -> store.archive(kbId,"doc1",false));
    }
    @Test void deletionDuringParsingSchedulesCleanupWithoutPublishing() throws Exception {
        register("doc1"); SyncJob job=ingestJob("doc1"); store.bindDocument(job,"remote-doc1");
        store.deleteDocument(kbId,"doc1");
        store.completeIndex(job,List.of(chunk("remote-doc1","c1","测试正文")));
        assertEquals("DELETED",store.document("doc1").getStatus());
        assertEquals(0,store.kb(kbId).getChunkCount());
        assertTrue(store.jobs(kbId).stream().anyMatch(j -> j.getOperation().equals("DELETE_DOC") && "remote-doc1".equals(j.getRemoteId())));
    }
    @Test void newRevisionDoesNotAcceptPreviousExecutionResult() throws Exception {
        register("doc1"); ready("doc1"); review("doc1","approved"); SyncJob completed=ingestJob("doc1");
        store.reprocess(kbId,"doc1");
        store.completeIndex(completed,List.of(chunk("remote-doc1","c1","过期执行结果")));
        assertEquals(2,store.document("doc1").getRevision());
        assertEquals(0,store.document("doc1").getIndexRevision());
        assertEquals("pending",store.document("doc1").getReviewStatus());
        assertFalse(store.document("doc1").getIsActive());
    }
    @Test void incompleteSnapshotRollsBackAllWrites() throws Exception {
        register("doc1"); SyncJob job=ingestJob("doc1"); store.bindDocument(job,"remote-doc1");
        assertThrows(RagflowException.class, () -> store.completeIndex(job,List.of(
                chunk("remote-doc1","c1","合成正文"),chunk("other","c2","跨文档正文"))));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM knowledge_document_chunk",Integer.class));
        assertEquals(0,store.document("doc1").getIndexRevision());
    }
    @Test void uploadTimeoutIsReconciledAfterRestartWithoutUploadingAgain() throws Exception {
        register("doc1"); SyncJob job=ingestJob("doc1"); store.phase(job,"UPLOAD_SENT");
        RagflowClient client=mock(RagflowClient.class);
        when(client.findDocument("dataset1","doc1-r1.txt")).thenReturn("remote-doc1");
        when(client.document("dataset1","remote-doc1")).thenReturn(json.readTree("{\"ingestion_status\":\"COMPLETED\",\"chunk_count\":1}"));
        when(client.chunks("dataset1","remote-doc1")).thenReturn(List.of(chunk("remote-doc1","c1","合成正文")));
        new RagflowSyncWorker(new RagflowStore(db,transactions),client,new RagflowProperties()).poll();
        verify(client,never()).upload(anyString(),anyString(),any());
        assertEquals("DONE",ingestJob("doc1").getStatus());
    }
    @Test void uncertainUploadWithoutRemoteMatchRequiresAttention() {
        register("doc1"); store.phase(ingestJob("doc1"),"UPLOAD_SENT");
        RagflowClient client=mock(RagflowClient.class);
        new RagflowSyncWorker(store,client,new RagflowProperties()).poll();
        assertEquals("ATTENTION",ingestJob("doc1").getStatus());
        verify(client,never()).upload(anyString(),anyString(),any());
        store.retry(kbId,ingestJob("doc1").getId(),false);
        assertEquals("UPLOAD_SENT",ingestJob("doc1").getPhase());
        new RagflowSyncWorker(store,client,new RagflowProperties()).poll();
        store.retry(kbId,ingestJob("doc1").getId(),true);
        assertEquals("PENDING",ingestJob("doc1").getPhase());
    }
    @Test void failedParseCanBeReprocessedWithCleanupAndFreshReview() throws Exception {
        register("doc1"); review("doc1", "approved");
        SyncJob failed = ingestJob("doc1"); store.bindDocument(failed, "remote-doc1");
        RagflowClient client = mock(RagflowClient.class);
        when(client.document("dataset1", "remote-doc1")).thenReturn(json.readTree("{\"ingestion_status\":\"FAILED\"}"));
        new RagflowSyncWorker(store, client, new RagflowProperties()).poll();
        assertEquals("ATTENTION", ingestJob("doc1").getStatus());

        store.reprocess(kbId, "doc1");

        assertEquals("DONE", store.jobs(kbId).stream().filter(j -> j.getId().equals(failed.getId())).findFirst().orElseThrow().getStatus());
        assertEquals(2, ingestJob("doc1").getRevision());
        assertEquals("PENDING", ingestJob("doc1").getPhase());
        assertNull(store.document("doc1").getRemoteDocumentId());
        assertEquals("pending", store.document("doc1").getReviewStatus());
        assertFalse(store.document("doc1").getIsActive());
        assertTrue(store.jobs(kbId).stream().anyMatch(j -> "DELETE_DOC".equals(j.getOperation())
                && "remote-doc1".equals(j.getRemoteId()) && j.getRevision() == 1));
    }
    @Test void reprocessCannotBypassRunningOrUncertainUpload() {
        register("doc1");
        assertThrows(IllegalArgumentException.class, () -> store.reprocess(kbId, "doc1"));
        SyncJob job = ingestJob("doc1");
        store.phase(job, "UPLOAD_SENT"); store.fail(job, "UPLOAD_RESULT_UNCERTAIN", false);
        assertThrows(IllegalArgumentException.class, () -> store.reprocess(kbId, "doc1"));
        assertEquals(1, store.document("doc1").getRevision());
        assertEquals("ATTENTION", ingestJob("doc1").getStatus());
    }
    @Test void missingAuditSchemaRollsBackApproval() throws Exception {
        register("doc1"); ready("doc1"); db.execute("DROP TABLE knowledge_governance_event");
        assertThrows(RuntimeException.class,()->review("doc1","approved"));
        assertEquals("pending",store.document("doc1").getReviewStatus());
        assertFalse(store.document("doc1").getIsActive());
    }
}
