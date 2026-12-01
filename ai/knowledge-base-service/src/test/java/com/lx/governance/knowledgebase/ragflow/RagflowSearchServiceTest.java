package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.lx.governance.knowledgebase.dto.SearchRequest;
import com.lx.governance.knowledgebase.service.MedicalMetadataNormalizer;
import com.lx.governance.knowledgebase.service.MedicalQueryUnderstandingService;
import com.lx.governance.knowledgebase.service.MedicalRetrievalAuditService;
import com.lx.governance.knowledgebase.service.MedicalRetrievalProfileService;
import com.lx.governance.knowledgebase.service.MedicalSearchRerankService;
import com.lx.governance.knowledgebase.service.MedicalSearchTermNormalizer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RagflowSearchServiceTest extends RagflowFixture {
    RagflowClient client=mock(RagflowClient.class);
    RagflowProperties props=new RagflowProperties();
    RagflowSearchService service() {
        return new RagflowSearchService(store,client,props,new MedicalRetrievalProfileService(new MedicalMetadataNormalizer()),
                new MedicalSearchTermNormalizer(json),new MedicalQueryUnderstandingService(),new MedicalSearchRerankService(),
                mock(MedicalRetrievalAuditService.class),new SimpleMeterRegistry());
    }
    SearchRequest request() { SearchRequest r=new SearchRequest();r.setQuery("合成问题");return r; }
    JsonNode valid() throws Exception { return chunk("remote-doc1","chunk-doc1",store.chunks("doc1").get(0).getContent()); }
    @Test void retrievesOnlyPublishedSnapshotsAndBoundsContext() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");props.setMaxContextCharacters(10);
        when(client.retrieve(any())).thenAnswer(inv -> {
            Map<String,Object> body=inv.getArgument(0);
            assertEquals(List.of("remote-doc1"),body.get("document_ids"));
            assertEquals(50,body.get("page_size"));assertEquals(1024,body.get("knn_top_k"));
            assertEquals(false,body.get("include_knowledge_compilation"));
            return List.of(valid(),chunk("remote-doc1","unknown","未受管片段"));
        });
        var response=service().search(kbId,request());
        assertEquals("HIT",response.getRetrievalStatus());
        assertEquals(1,response.getTotalCount());
        assertEquals(10,response.getResults().get(0).getContent().length());
        assertEquals("doc1",response.getResults().get(0).getDocId());
        assertEquals(true,response.getResults().get(0).getMetadata().get("truncated"));
    }
    @Test void changedRemoteTextAndCrossDatasetNeverBecomeEvidence() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");
        var changed=chunk("remote-doc1","chunk-doc1","远端被修改的正文");
        var cross=valid().deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)cross).put("dataset_id","other");
        when(client.retrieve(any())).thenReturn(List.of(changed,cross));
        assertEquals("EMPTY",service().search(kbId,request()).getRetrievalStatus());
    }
    @Test void revokedDuringRequestIsFilteredAfterRemoteResponse() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");var result=valid();
        when(client.retrieve(any())).thenAnswer(inv->{store.archive(kbId,"doc1",true);return List.of(result);});
        assertEquals("EMPTY",service().search(kbId,request()).getRetrievalStatus());
    }
    @Test void emptyDocumentWhitelistNeverQueriesWholeDataset() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");var request=request();request.setDocIds(List.of());
        assertEquals("EMPTY",service().search(kbId,request).getRetrievalStatus());verifyNoInteractions(client);
    }
    @Test void noPublishedAndDependencyFailureAreDifferentStates() throws Exception {
        register("doc1");ready("doc1");
        assertEquals("NO_PUBLISHED_EVIDENCE",service().search(kbId,request()).getRetrievalStatus());
        review("doc1","approved");when(client.retrieve(any())).thenThrow(new RagflowException("TIMEOUT",true));
        var response=service().search(kbId,request());
        assertEquals("UNAVAILABLE",response.getRetrievalStatus());assertFalse(response.getSuccess());
    }
    @Test void rerankMustBeConfiguredAndRunsOnlyOnRemote() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");var request=request();request.setRerank(true);
        assertEquals("RERANK_NOT_CONFIGURED",service().search(kbId,request).getDegradedReason());
        props.setRerankModel("test-reranker");when(client.retrieve(any())).thenAnswer(inv->{
            Map<String,Object> body=inv.getArgument(0);assertEquals("test-reranker",body.get("rerank_id"));return List.of(valid());});
        assertEquals("HIT",service().search(kbId,request).getRetrievalStatus());
        verify(client,times(1)).retrieve(any());
    }
    @Test void fieldValuesUseOrWithinFieldAndAndAcrossFields() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");var request=request();
        request.setTags(List.of("source_type:guideline","source_type:hospital","population:成人"));
        assertTrue(RagflowSearchService.matches(request,store.document("doc1")));
        request.setTags(List.of("source_type:guideline","population:儿童"));
        assertFalse(RagflowSearchService.matches(request,store.document("doc1")));
    }
    @Test void invalidOrExpiredEvidenceIsExcluded() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");
        db.update("UPDATE knowledge_document SET tags=CONCAT(tags,',expires_at:2000-01-01') WHERE doc_id='doc1'");
        assertEquals("NO_PUBLISHED_EVIDENCE",service().search(kbId,request()).getRetrievalStatus());verifyNoInteractions(client);
    }
    @Test void patientProfileCanRetrieveApprovedGuidelines() throws Exception {
        register("doc1");ready("doc1");review("doc1","approved");
        var request=request();request.setRetrievalProfile("patient_education");
        when(client.retrieve(any())).thenReturn(List.of(valid()));
        assertEquals("HIT",service().search(kbId,request).getRetrievalStatus());
    }
}
