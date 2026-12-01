package com.lx.governance.knowledgebase.controller;

import com.lx.governance.knowledgebase.dto.SearchResponse;
import com.lx.governance.knowledgebase.ragflow.RagflowSearchService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SearchControllerDegradationTest {
    @Test void malformedDateIsRejectedInsteadOfBecomingAnEmptySearch() throws Exception {
        var service = mock(RagflowSearchService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new SearchController(service)).build();
        mvc.perform(post("/api/kb/kb1/search").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":\"合成问题\",\"publishDateFrom\":\"2026-02-30\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void preservesUnavailableStatusInsteadOfReportingEmptySuccess() throws Exception {
        var service=mock(RagflowSearchService.class);
        when(service.search(eq("kb1"),any())).thenReturn(SearchResponse.builder().success(false).backend("ragflow")
                .retrievalStatus("UNAVAILABLE").degradedReason("TIMEOUT").results(List.of()).totalCount(0).build());
        var mvc=MockMvcBuilders.standaloneSetup(new SearchController(service)).build();
        mvc.perform(post("/api/kb/kb1/search").contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"合成测试\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.success").value(false))
                .andExpect(jsonPath("$.data.retrievalStatus").value("UNAVAILABLE"));
        mvc.perform(post("/api/kb/kb1/search").contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"合成测试\",\"topK\":null}"))
                .andExpect(status().isBadRequest());
    }
}
