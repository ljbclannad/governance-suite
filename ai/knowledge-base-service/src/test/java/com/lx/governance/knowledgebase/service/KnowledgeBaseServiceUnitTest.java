package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.ragflow.RagflowFixture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class KnowledgeBaseServiceUnitTest extends RagflowFixture {
    @Test void repeatedCreateUsesSameIdentityAndJob() {
        KnowledgeBaseService service=new KnowledgeBaseService(store);
        assertEquals(kbId,service.createKnowledgeBase(createRequest("test-request")).getKbId());
        assertEquals(1,store.jobs(kbId).size());
    }
    @Test void keyCannotBeReusedForDifferentContent() {
        var request=createRequest("test-request"); request.setName("另一知识库");
        assertThrows(IllegalArgumentException.class,()->store.create(request));
    }
    @Test void deletionIsLocalFirstAndRetainsRemoteCleanupTask() {
        KnowledgeBaseService service=new KnowledgeBaseService(store);
        service.deleteKnowledgeBase(kbId);
        assertNull(service.getByKbId(kbId));
        assertTrue(store.jobs(kbId).stream().anyMatch(j -> j.getOperation().equals("DELETE_KB") && "dataset1".equals(j.getRemoteId())));
    }
}
