package com.lx.governance.vectormemory.controller;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.lx.governance.vectormemory.application.retrieval.MemoryQueryService;
import com.lx.governance.vectormemory.application.retrieval.MemoryRetrievalService;
import com.lx.governance.vectormemory.domain.retrieval.StructuredMemoryQueryCompiler;
import com.lx.governance.vectormemory.domain.lifecycle.MemoryTypeNormalizer;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MemoryQueryControllerTest {
    private static final String REQUEST = """
            {"groupId":"g","customerId":"p","query":"原始问题","topK":10,
             "memoryTypes":["OTHER"],"minConfidence":0.1,"recentDays":100,
             "structuredQuery":{"semanticQuery":"合成检索词",
                "filter":{"memoryTypes":["DIET"],"minConfidence":0.8,"verifiedOnly":true,"recentDays":7}}}
            """;

    @Test
    void preservesStructuredQueryPrecedenceAndTenantBoundary() throws Exception {
        var retrieval = mock(MemoryRetrievalService.class);
        when(retrieval.retrieveGroupMemories("合成检索词", "g", "p", 10, Set.of("DIET"), 0.8, true, 7))
                .thenReturn(List.of());
        var queries = new MemoryQueryService(retrieval, new StructuredMemoryQueryCompiler(new MemoryTypeNormalizer()));
        var mvc = MockMvcBuilders.standaloneSetup(new MemoryQueryController(queries, "synthetic")).build();
        mvc.perform(post("/internal/memories/search").header("X-AI-Context-Token", "synthetic")
                .header("X-Correlation-Id", "test-trace").contentType(MediaType.APPLICATION_JSON).content(REQUEST))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").isEmpty()).andExpect(jsonPath("$.correlationId").value("test-trace"));
        verify(retrieval).retrieveGroupMemories("合成检索词", "g", "p", 10, Set.of("DIET"), 0.8, true, 7);
        for (String invalid : List.of(REQUEST.replace("\"topK\":10", "\"topK\":21"),
                REQUEST.replace("\"customerId\":\"p\"", "\"customerId\":\"\""),
                REQUEST.replace("\"groupId\":\"g\"", "\"groupId\":null"))) {
            mvc.perform(post("/internal/memories/search").header("X-AI-Context-Token", "synthetic")
                    .contentType(MediaType.APPLICATION_JSON).content(invalid)).andExpect(status().isBadRequest());
        }
        verifyNoMoreInteractions(retrieval);
    }

    @Test
    void preservesFlatFiltersAndDefaultTopK() throws Exception {
        var retrieval = mock(MemoryRetrievalService.class);
        var queries = new MemoryQueryService(retrieval, new StructuredMemoryQueryCompiler(new MemoryTypeNormalizer()));
        var mvc = MockMvcBuilders.standaloneSetup(new MemoryQueryController(queries, "synthetic")).build();
        mvc.perform(post("/internal/memories/search").header("X-AI-Context-Token", "synthetic")
                .contentType(MediaType.APPLICATION_JSON).content("""
                {"groupId":"g","customerId":"p","query":"合成问题","memoryTypes":["DIET"],
                 "minConfidence":0.7,"recentDays":30,"verifiedOnly":true}
                """))
                .andExpect(status().isOk());
        verify(retrieval).retrieveGroupMemories("合成问题", "g", "p", 5, Set.of("DIET"), 0.7, true, 30);
    }

    @Test
    void rejectsUnauthenticatedCallsAndReportsDependencyFailure() throws Exception {
        var queries = mock(MemoryQueryService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new MemoryQueryController(queries, "synthetic")).build();
        mvc.perform(post("/internal/memories/search").contentType(MediaType.APPLICATION_JSON).content(REQUEST))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/memories/search").header("X-AI-Context-Token", "wrong")
                .contentType(MediaType.APPLICATION_JSON).content(REQUEST)).andExpect(status().isUnauthorized());
        var unconfigured = MockMvcBuilders.standaloneSetup(new MemoryQueryController(queries, "")).build();
        unconfigured.perform(post("/internal/memories/search").contentType(MediaType.APPLICATION_JSON).content(REQUEST))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(queries);
        when(queries.query(any())).thenThrow(new IllegalStateException("合成依赖故障"));
        mvc.perform(post("/internal/memories/search").header("X-AI-Context-Token", "synthetic")
                .contentType(MediaType.APPLICATION_JSON).content(REQUEST)).andExpect(status().isServiceUnavailable());
    }
}
