package com.lx.governance.knowledgebase.ragflow;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RagflowSchemaTest extends RagflowFixture {
    @Test void bothFreshInitializationEntrypointsContainIdenticalTables() throws Exception {
        String module = Files.readString(Path.of("src/main/resources/db/init_kb_service.sql"));
        String root = Files.readString(Path.of("../init-databases.sql"));
        var definitions = Pattern.compile("CREATE TABLE (knowledge_\\w+) \\(.*?;", Pattern.DOTALL).matcher(module);
        int tables = 0;
        while (definitions.find()) {
            assertTrue(root.contains(definitions.group()), "初始化定义漂移：" + definitions.group(1));
            tables++;
        }
        assertEquals(6, tables);
        assertFalse(module.contains("IF NOT EXISTS"), "已有表应报错，不得静默跳过不匹配结构");
        for (String obsolete : List.of("milvus_collection", "embedding_dimension", "chunk_overlap", "duplicate_status", "semantic_dedup_result"))
            assertFalse(module.contains(obsolete), obsolete);
    }

    @Test void duplicateRemoteChunkCannotPartiallyReplaceSnapshot() throws Exception {
        register("doc1"); SyncJob job = ingestJob("doc1"); store.bindDocument(job, "remote-doc1");
        assertThrows(RuntimeException.class, () -> store.completeIndex(job, List.of(
                chunk("remote-doc1", "same", "正文一"), chunk("remote-doc1", "same", "正文二"))));
        assertEquals(0, store.document("doc1").getIndexRevision());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM knowledge_document_chunk", Integer.class));
    }
}
