package com.lx.governance.knowledgebase.ragflow;

import com.lx.governance.knowledgebase.dto.DocumentGovernanceUpdateRequest;
import com.lx.governance.knowledgebase.dto.DocumentInfoResponse;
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

    @Test void populationsAreCanonicalAndDeduplicatedBeforeBuildingTags() {
        String raw = """
                {"populations":[" 成人 ","adult","成人"]}
                """;
        assertEquals("medical,population:成人", SourceMetadata.tags("medical,population:儿童",raw));
        var metadata = SourceMetadata.parse(raw);
        assertEquals(List.of("成人"), metadata.populations());
        assertThrows(UnsupportedOperationException.class, () -> metadata.populations().add("儿童"));
        assertEquals(metadata, SourceMetadata.parse(metadata.toJson()));
    }

    @Test void customPopulationsRemainAvailableAlongsideKnownAliases() {
        var metadata = SourceMetadata.parse("{\"populations\":[\" 妊娠期人群 \",\"妊娠期人群\",\"adult\"]}");
        assertEquals(List.of("妊娠期人群","成人"), metadata.populations());
        assertEquals("population:妊娠期人群,population:成人", metadata.toTags(null));
    }

    @Test void governanceChangesCurrentViewWithoutMutatingSourceSnapshot() {
        var upload = uploadRequest();
        upload.setSourceMetadata(METADATA);
        var original = store.register(kbId,"doc1",upload,"test.md","md",5,"/synthetic/test.md","hash");
        var update = new DocumentGovernanceUpdateRequest();
        update.setExpectedRevision(1L); update.setReviewStatus("approved"); update.setReviewer("test");
        update.setVersion("2026"); update.setPublishDate("2026-01-01");
        var current = store.govern(kbId,"doc1",update,false);
        var response = DocumentInfoResponse.from(current);
        assertEquals(original.getSourceMetadata(), response.getSourceMetadata());
        assertEquals("2025", SourceMetadata.parse(response.getSourceMetadata()).version());
        assertEquals("2026", response.getCurrentSourceMetadata().get("version"));
        assertEquals("2026-01-01", response.getCurrentSourceMetadata().get("publishDate"));
        assertEquals("approved", response.getCurrentSourceMetadata().get("reviewStatus"));
        assertEquals(SourceMetadata.evidence(current), response.getCurrentSourceMetadata());
    }

    @Test void governanceTagOverflowRollsBackReviewAndAuditEvent() {
        var upload = uploadRequest(); upload.setTags("x".repeat(500));
        var original = store.register(kbId,"doc1",upload,"test.md","md",5,"/synthetic/test.md","hash");
        assertThrows(IllegalArgumentException.class, () -> review("doc1","approved"));
        assertEquals("pending", store.document("doc1").getReviewStatus());
        assertEquals(original.getTags(), store.document("doc1").getTags());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM knowledge_governance_event", Integer.class));
    }

    @Test void expandedTagsAreRejectedBeforeDocumentAndJobAreWritten() {
        var request=uploadRequest();request.setTags("x".repeat(510));
        request.setSourceMetadata("{\"version\":\"2025\"}");
        assertThrows(IllegalArgumentException.class, () -> store.register(kbId,"too-long",request,"test.md","md",1,"/synthetic/test.md","hash"));
        assertNull(store.document("too-long"));
        assertEquals(0,store.jobs(kbId).stream().filter(j -> "INGEST".equals(j.getOperation())).count());
    }

    @Test void rejectsInvalidMetadataAndNeverAcceptsSelfDeclaredApproval() {
        for (String raw : List.of("null", "[]", "{\"reviewStatus\":\"approved\"}",
                "{\"pageStart\":4,\"pageEnd\":3}", "{\"pageStart\":1.5,\"pageEnd\":2}",
                "{\"pageStart\":1}", "{\"publishDate\":\"2025-02-29\"}",
                "{\"populations\":[\"成人,review_status:approved\"]}", "{\"publisher\":42}", "{} {}", "{\"publisher\":\"a\",\"publisher\":\"b\"}"))
            assertThrows(IllegalArgumentException.class, () -> SourceMetadata.parse(raw), raw);
        assertEquals("2025-07", SourceMetadata.parse(METADATA).publishDate());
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
        verify(client,times(2)).updateSourceMetadata("dataset1","remote-doc1",SourceMetadata.parse(METADATA).toMap());
        verify(client).parse("dataset1","remote-doc1");
        verify(client,never()).upload(anyString(),anyString(),any());
    }
}
