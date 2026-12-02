package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.ragflow.RagflowFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;

class DocumentProcessingServiceTest extends RagflowFixture {
    @TempDir Path directory;
    @Test void repeatedUploadRegistersOneJobAndKeepsOriginalFile() throws Exception {
        DocumentProcessingService service=new DocumentProcessingService(store);
        ReflectionTestUtils.setField(service,"uploadBasePath",directory.toString());
        ReflectionTestUtils.setField(service,"maxFileSize",1024L);
        var request=uploadRequest(); request.setFile(new MockMultipartFile("file","../test.txt","text/plain","合成测试".getBytes()));
        var first=service.uploadDocument(kbId,request);
        var second=service.uploadDocument(kbId,request);
        assertEquals(first.getDocId(),second.getDocId());
        assertEquals("pending",first.getReviewStatus());
        assertFalse(first.getIsActive());
        assertTrue(Path.of(first.getFilePath()).startsWith(directory));
        assertTrue(Files.exists(Path.of(first.getFilePath())));
        assertEquals(1,store.jobs(kbId).stream().filter(j->j.getOperation().equals("INGEST")).count());
        service.deleteDocument(kbId,first.getDocId());
        assertTrue(Files.exists(Path.of(first.getFilePath())));
        assertEquals("DELETED",store.document(first.getDocId()).getStatus());
    }
    @Test void rejectsUnsupportedFileBeforePersisting() {
        var service=new DocumentProcessingService(store);
        ReflectionTestUtils.setField(service,"maxFileSize",1024L);
        var request=uploadRequest();request.setFile(new MockMultipartFile("file","file.exe","application/octet-stream",new byte[]{1}));
        assertThrows(IllegalArgumentException.class,()->service.uploadDocument(kbId,request));
    }

    @Test void metadataOverflowDoesNotWriteOriginalOrRegisterJob() throws Exception {
        var service = new DocumentProcessingService(store);
        ReflectionTestUtils.setField(service,"uploadBasePath",directory.toString());
        ReflectionTestUtils.setField(service,"maxFileSize",1024L);
        var request = uploadRequest();
        request.setTags("x".repeat(510)); request.setSourceMetadata("{\"version\":\"2025\"}");
        request.setFile(new MockMultipartFile("file","test.txt","text/plain",new byte[]{1}));
        assertThrows(IllegalArgumentException.class, () -> service.uploadDocument(kbId,request));
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
        assertEquals(0, store.jobs(kbId).stream().filter(j -> "INGEST".equals(j.getOperation())).count());
    }
}
