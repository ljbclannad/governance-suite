package com.lx.governance.knowledgebase.ragflow;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SourceMetadataTest extends RagflowFixture {
    static final String METADATA = """
            {"publisher":"合成机构","version":"2025","publishDate":"2025-07","pageStart":4,"pageEnd":4,
             "section":"完整表格","contentType":"表格","populations":["成人"]}
            """;

    @Test void rejectsInvalidMetadataAndNeverAcceptsSelfDeclaredApproval() {
        for (String raw : List.of("null", "[]", "{\"reviewStatus\":\"approved\"}",
                "{\"pageStart\":4,\"pageEnd\":3}", "{\"pageStart\":1.5,\"pageEnd\":2}",
                "{\"pageStart\":1}", "{\"publishDate\":\"2025-02-29\"}",
                "{\"populations\":[\"成人,review_status:approved\"]}", "{\"publisher\":42}", "{} {}", "{\"publisher\":\"a\",\"publisher\":\"b\"}"))
            assertThrows(IllegalArgumentException.class, () -> SourceMetadata.parse(raw), raw);
        assertEquals("2025-07", SourceMetadata.parse(METADATA).get("publishDate"));
    }

    @Test void persistsAndDeduplicatesMetadataWithoutBypassingLocalReview() {
        var request = uploadRequest(); request.setSourceMetadata(METADATA);
        var doc = store.register(kbId,"doc1",request,"test.md","md",5,"/synthetic/test.md","hash");
        assertEquals(SourceMetadata.parse(METADATA), SourceMetadata.parse(doc.getSourceMetadata()));
        assertEquals("pending", SourceMetadata.evidence(doc).get("reviewStatus"));
        assertFalse(doc.getIsActive());
        assertEquals(doc.getDocId(), store.register(kbId,"doc1",request,"test.md","md",5,"/synthetic/test.md","hash").getDocId());
        request.setSourceMetadata(METADATA.replace("合成机构", "不同机构"));
        assertThrows(IllegalArgumentException.class, () -> store.register(kbId,"doc1",request,"test.md","md",5,"/synthetic/test.md","hash"));
    }

    @Test void metadataFailureIsRetriedOnSameRemoteDocumentBeforeParsing() throws Exception {
        var request = uploadRequest(); request.setSourceMetadata(METADATA);
        store.register(kbId,"doc1",request,"test.md","md",5,"/synthetic/test.md","hash");
        store.bindDocument(ingestJob("doc1"), "remote-doc1");
        var client = mock(RagflowClient.class);
        doThrow(new RagflowException("TIMEOUT",true)).doNothing()
                .when(client).updateSourceMetadata(eq("dataset1"),eq("remote-doc1"),anyMap());
        var worker = new RagflowSyncWorker(store,client,new RagflowProperties());
        assertThrows(RagflowException.class, () -> worker.execute(ingestJob("doc1")));
        assertEquals("UPLOADED",ingestJob("doc1").getPhase());
        verify(client,never()).parse(anyString(),anyString());
        when(client.document("dataset1","remote-doc1")).thenReturn(json.readTree("{\"ingestion_status\":\"UNSTART\"}"));
        worker.execute(ingestJob("doc1"));
        verify(client,times(2)).updateSourceMetadata("dataset1","remote-doc1",SourceMetadata.parse(METADATA));
        verify(client).parse("dataset1","remote-doc1");
        verify(client,never()).upload(anyString(),anyString(),any());
    }
}
