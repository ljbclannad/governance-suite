package com.lx.governance.knowledgebase.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import java.util.List;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.dto.LocalBatchImportRequest;
import com.lx.governance.knowledgebase.dto.LocalBatchImportResponse;
import com.lx.governance.knowledgebase.dto.UploadDocumentRequest;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;

class LocalDocumentBatchImportServiceTest {

    @Test void invalidItemsDoNotAbortLaterItemsInPreviewOrImport() throws Exception {
        Path directory=Files.createTempDirectory("kb-batch-isolation-");
        Files.writeString(directory.resolve("good.md"),"合成完整资料");
        Path manifest=directory.resolve("manifest.json");
        Files.writeString(manifest,"""
                {"documents":[
                  {"path":"good.md","sourceMetadata":{"pageStart":4,"pageEnd":3}},
                  {"path":"good.md","tags":{"wrong":"type"}},
                  null,
                  {"path":"good.md","title":"有效资料","sourceMetadata":{"populations":[" 成人 ","成人"],"version":"2025"}}
                ]}
                """);
        for (boolean dryRun:List.of(true,false)) {
            var processor=mock(DocumentProcessingService.class);
            var doc=new KnowledgeDocument();doc.setDocId("doc-valid");doc.setStatus("UPLOADED");
            when(processor.uploadDocument(any(),any())).thenReturn(doc);
            var service=new LocalDocumentBatchImportService(processor,new MedicalMetadataNormalizer(),new ObjectMapper());
            var request=new LocalBatchImportRequest();request.setManifestPath(manifest.toString());request.setDryRun(dryRun);
            var response=assertDoesNotThrow(()->service.importFromManifest("kb_test",request));
            assertEquals(4,response.getTotalFiles());
            assertEquals(List.of("FAILED","FAILED","FAILED",dryRun?"DRY_RUN":"UPLOADED"),response.getItems().stream().map(i->i.getStatus()).toList());
            assertEquals(dryRun?0:1,response.getImportedDocuments());
            assertEquals(dryRun?4:3,response.getSkippedDocuments());
            assertTrue(response.getItems().get(3).getTags().contains("population:成人"));
            if(dryRun) verifyNoInteractions(processor);else verify(processor,times(1)).uploadDocument(any(),any());
        }
    }

    @Test void previewAndImportUseIdenticalFinalTags() throws Exception {
        Path directory=Files.createTempDirectory("kb-batch-preview-");Files.writeString(directory.resolve("good.md"),"合成完整资料");
        Path manifest=directory.resolve("manifest.json");
        Files.writeString(manifest,"""
                {"documents":[{"path":"good.md","population":"child","version":"2024","tags":["review_status:approved"],
                "sourceMetadata":{"populations":[" 成人 ","adult"],"version":"2025"}}]}
                """);
        var processor=mock(DocumentProcessingService.class);var document=new KnowledgeDocument();document.setStatus("UPLOADED");
        when(processor.uploadDocument(any(),any())).thenReturn(document);
        var service=new LocalDocumentBatchImportService(processor,new MedicalMetadataNormalizer(),new ObjectMapper());
        var request=new LocalBatchImportRequest();request.setManifestPath(manifest.toString());request.setDryRun(true);
        var preview=service.importFromManifest("kb_test",request).getItems().get(0);
        request.setDryRun(false);var actual=service.importFromManifest("kb_test",request).getItems().get(0);
        var captor=ArgumentCaptor.forClass(UploadDocumentRequest.class);verify(processor).uploadDocument(any(),captor.capture());
        assertEquals(preview.getTags(),actual.getTags());assertEquals(preview.getTags(),captor.getValue().getTags());
        assertEquals(preview.getSourceMetadata(),actual.getSourceMetadata());
        assertEquals(preview.getSourceMetadata(),captor.getValue().getSourceMetadata());
        assertTrue(preview.getTags().contains("version:2025"));
        assertTrue(preview.getTags().contains("population:成人"));
        assertTrue(!preview.getTags().contains("review_status:") && !preview.getTags().contains("population:儿童"));
    }

    @Test void missingFileAndImportExceptionDoNotPreventLaterSuccess() throws Exception {
        Path directory = Files.createTempDirectory("kb-batch-failure-");
        Files.writeString(directory.resolve("good.md"),"合成资料");
        Path manifest = directory.resolve("manifest.json");
        Files.writeString(manifest,"""
                {"documents":[{"path":"missing.md"},{"path":"good.md"},{"path":"good.md"}]}
                """);
        var processor = mock(DocumentProcessingService.class);
        var document = new KnowledgeDocument(); document.setDocId("doc-last"); document.setStatus("UPLOADED");
        when(processor.uploadDocument(any(),any())).thenThrow(new IllegalStateException("合成数据库故障")).thenReturn(document);
        var service = new LocalDocumentBatchImportService(processor,new MedicalMetadataNormalizer(),new ObjectMapper());
        var request = new LocalBatchImportRequest(); request.setManifestPath(manifest.toString()); request.setDryRun(false);
        var response = service.importFromManifest("kb_test",request);
        assertEquals(List.of("FILE_NOT_FOUND","FAILED","UPLOADED"), response.getItems().stream().map(i -> i.getStatus()).toList());
        assertEquals(List.of(1,2,3), response.getItems().stream().map(i -> i.getItemIndex()).toList());
        assertEquals("IMPORT_FAILED", response.getItems().get(1).getErrorCode());
        assertEquals(1,response.getImportedDocuments());
        verify(processor,times(2)).uploadDocument(any(),any());
    }

    @Test void malformedManifestNeverStartsImport() throws Exception {
        Path manifest = Files.createTempFile("kb-batch-invalid-", ".json");
        var processor = mock(DocumentProcessingService.class);
        var service = new LocalDocumentBatchImportService(processor,new MedicalMetadataNormalizer(),new ObjectMapper());
        var request = new LocalBatchImportRequest(); request.setManifestPath(manifest.toString()); request.setDryRun(false);
        for (String raw : List.of("{\"documents\":[{}", "{\"documents\":{}}", "{\"documents\":[]} {}")) {
            Files.writeString(manifest,raw);
            assertThrows(Exception.class, () -> service.importFromManifest("kb_test",request));
        }
        verifyNoInteractions(processor);
    }

    @Test
    void shouldImportMarkdownFilesFromManifestWithNormalizedMetadata() throws Exception {
        Path tempDir = Files.createTempDirectory("kb-local-import-test");
        Path markdown = tempDir.resolve("hypertension-guide.md");
        Files.writeString(markdown, "# 高血压运动管理\n\n建议每周进行中等强度有氧运动。\n");
        Path manifest = tempDir.resolve("manifest.json");
        Files.writeString(manifest, """
                {
                  "manifestVersion": "1.0",
                  "libraryName": "medical-seed-library",
                  "documents": [
                    {
                      "path": "hypertension-guide.md",
                      "title": "高血压运动管理",
                      "sourceMetadata": {"publisher":"合成机构", "pageStart":2, "pageEnd":2, "contentType":"正文"},
                      "tags": ["慢病管理", "运动"],
                      "businessDomain": "chronic_disease",
                      "source": "seed_library",
                      "applicableScope": "doctor_assistant",
                      "trustLevel": "HIGH",
                      "documentType": "guideline",
                      "disease": "hypertension",
                      "population": "adult",
                      "region": "中国",
                      "version": "2024",
                      "publishDate": "2024-05-01"
                    }
                  ]
                }
                """);

        DocumentProcessingService processingService = mock(DocumentProcessingService.class);
        KnowledgeDocument imported = new KnowledgeDocument();
        imported.setDocId("doc-001");
        imported.setStatus("ACTIVE");
        when(processingService.uploadDocument(eq("kb-001"), any())).thenReturn(imported);

        LocalDocumentBatchImportService service = new LocalDocumentBatchImportService(
                processingService,
                new MedicalMetadataNormalizer(),
                new ObjectMapper());

        LocalBatchImportRequest request = new LocalBatchImportRequest();
        request.setManifestPath(manifest.toString());
        request.setDryRun(false);
        request.setCreatedBy("seed-import");

        LocalBatchImportResponse response = service.importFromManifest("kb-001", request);

        assertEquals(1, response.getImportedDocuments());
        assertEquals(0, response.getSkippedDocuments());
        assertEquals("ACTIVE", response.getItems().get(0).getStatus());
        assertEquals("doc-001", response.getItems().get(0).getDocId());

        org.mockito.ArgumentCaptor<UploadDocumentRequest> captor =
                org.mockito.ArgumentCaptor.forClass(UploadDocumentRequest.class);
        verify(processingService).uploadDocument(eq("kb-001"), captor.capture());
        UploadDocumentRequest upload = captor.getValue();
        assertEquals("高血压运动管理", upload.getTitle());
        assertEquals("合成机构", new ObjectMapper().readTree(upload.getSourceMetadata()).path("publisher").asText());
        assertTrue(upload.getTags().contains("doc_type:指南"));
        assertTrue(upload.getTags().contains("disease:高血压"));
        assertEquals("chronic_disease", upload.getBusinessDomain());
        assertEquals("doctor_assistant", upload.getApplicableScope());
        assertEquals("HIGH", upload.getTrustLevel());
    }
}
