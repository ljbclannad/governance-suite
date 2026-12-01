package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.ragflow.RagflowFixture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 全新初始化结构上的并发建库测试，不依赖外部 MySQL 或 RAGFlow。 */
class KnowledgeBaseServiceTest extends RagflowFixture {
    @Test void concurrentCreateWithOneKeyDoesNotDuplicateLocalIdentityOrJob() throws Exception {
        var executor=Executors.newFixedThreadPool(2);
        try {
            var first=executor.submit(()->store.create(createRequest("concurrent")));
            var second=executor.submit(()->store.create(createRequest("concurrent")));
            String id=first.get(5,TimeUnit.SECONDS).getKbId();
            assertEquals(id,second.get(5,TimeUnit.SECONDS).getKbId());
            assertEquals(1,store.jobs(id).size());
        } finally { executor.shutdownNow(); }
    }
}
