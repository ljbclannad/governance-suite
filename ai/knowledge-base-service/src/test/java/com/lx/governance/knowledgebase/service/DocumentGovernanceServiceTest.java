package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.ragflow.RagflowFixture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DocumentGovernanceServiceTest extends RagflowFixture {
    @Test void archiveAndActivateRespectApprovalAndDoNotDoubleCount() throws Exception {
        register("doc1");ready("doc1");
        var service=new DocumentProcessingService(store);
        assertThrows(IllegalArgumentException.class,()->service.activateDocument(kbId,"doc1"));
        review("doc1","approved");
        service.archiveDocument(kbId,"doc1");service.archiveDocument(kbId,"doc1");
        assertEquals(0,store.kb(kbId).getDocumentCount());
        service.activateDocument(kbId,"doc1");service.activateDocument(kbId,"doc1");
        assertEquals(1,store.kb(kbId).getDocumentCount());
    }
    @Test void crossLibraryGovernanceIsRejected() {
        register("doc1"); String other=store.create(createRequest("other")).getKbId();
        assertThrows(IllegalArgumentException.class,()->store.archive(other,"doc1",true));
        assertFalse(store.document("doc1").getIsArchived());
    }
}
