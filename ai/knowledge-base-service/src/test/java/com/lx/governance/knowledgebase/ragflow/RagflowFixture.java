package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.dto.CreateKnowledgeBaseRequest;
import com.lx.governance.knowledgebase.dto.DocumentGovernanceUpdateRequest;
import com.lx.governance.knowledgebase.dto.UploadDocumentRequest;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

public class RagflowFixture {
    protected RagflowStore store;
    protected JdbcTemplate db;
    protected DataSourceTransactionManager transactions;
    protected final ObjectMapper json = new ObjectMapper();
    protected String kbId;

    @BeforeEach
    public void database() throws Exception {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        initializeSchema(db);
        transactions = new DataSourceTransactionManager(source);
        store = new RagflowStore(db, transactions);
        kbId = store.create(createRequest("test-request")).getKbId();
        store.bindDataset(store.jobs(kbId).get(0), "dataset1");
    }

    static void initializeSchema(JdbcTemplate db) throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/init_kb_service.sql"))
                .replace("USE governance;", "").replaceAll("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='[^']*'", "");
        int tableNumber = 0;
        // H2 的索引名在 schema 内唯一，MySQL 的索引名仅在表内唯一。
        for (String statement : sql.split(";")) if (!statement.isBlank()) {
            db.execute(statement.replaceAll("INDEX idx_", "INDEX idx_" + tableNumber++ + "_"));
        }
    }

    protected CreateKnowledgeBaseRequest createRequest(String key) {
        CreateKnowledgeBaseRequest r = new CreateKnowledgeBaseRequest();
        r.setRequestKey(key); r.setName("合成测试知识库"); r.setDescription("离线测试"); r.setCreatedBy("test");
        return r;
    }
    protected UploadDocumentRequest uploadRequest() {
        UploadDocumentRequest r = new UploadDocumentRequest();
        r.setTitle("合成测试资料"); r.setTags("doc_type:指南,source_type:guideline,population:成人");
        r.setBusinessDomain("medical"); r.setApplicableScope("doctor_assistant,patient_education");
        r.setSource("synthetic"); r.setTrustLevel("HIGH"); r.setCreatedBy("test");
        return r;
    }
    protected KnowledgeDocument register(String docId) {
        return store.register(kbId, docId, uploadRequest(), "test.txt", "txt", 5, "/synthetic/test.txt", "hash-" + docId);
    }
    protected SyncJob ingestJob(String docId) {
        return store.jobs(kbId).stream().filter(j -> "INGEST".equals(j.getOperation()) && docId.equals(j.getDocId()))
                .reduce((a,b) -> b).orElseThrow();
    }
    protected JsonNode chunk(String remoteDoc, String id, String content) throws Exception {
        return json.readTree(json.writeValueAsString(Map.of("id", id, "document_id", remoteDoc,
                "dataset_id", "dataset1", "content", content, "positions", List.of(List.of(1,2,3,4,5)), "similarity", 0.8)));
    }
    protected void ready(String docId) throws Exception {
        SyncJob job = ingestJob(docId);
        store.bindDocument(job, "remote-" + docId);
        store.completeIndex(job, List.of(chunk(job.getRemoteId(), "chunk-" + docId, "合成资料：请根据审核通过的材料核对内容，本文仅用于测试。")));
    }
    protected void review(String docId, String status) {
        DocumentGovernanceUpdateRequest request = new DocumentGovernanceUpdateRequest();
        request.setExpectedRevision(store.document(docId).getRevision());
        request.setReviewStatus(status); request.setReviewer("test-reviewer");
        store.govern(kbId, docId, request, false);
    }
}
