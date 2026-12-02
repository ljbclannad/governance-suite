package com.lx.governance.knowledgebase.service;

import com.lx.governance.knowledgebase.dto.UploadDocumentRequest;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import com.lx.governance.knowledgebase.entity.KnowledgeDocumentChunk;
import com.lx.governance.knowledgebase.ragflow.RagflowStore;
import com.lx.governance.knowledgebase.ragflow.SourceMetadata;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** 原件持久化后登记异步任务；HTTP 上传请求不等待解析或模型调用。 */
@Service
@RequiredArgsConstructor
public class DocumentProcessingService {
    private final RagflowStore store;
    @Value("${knowledge-base.storage.upload-path:data/kb/uploads}")
    private String uploadBasePath;
    @Value("${knowledge-base.document.max-file-size:20971520}")
    private long maxFileSize;

    public KnowledgeDocument uploadDocument(String kbId, UploadDocumentRequest request) throws Exception {
        SourceMetadata.normalizeUpload(request);
        MultipartFile file = request.getFile();
        if (file == null) throw new IllegalArgumentException("文件不能为空");
        if (kbId == null || !kbId.matches("kb_[A-Za-z0-9]+")) throw new IllegalArgumentException("知识库标识无效");
        String name = file.getOriginalFilename() == null ? "" : Path.of(file.getOriginalFilename()).getFileName().toString();
        String type = validateFile(name,file.getSize(),maxFileSize);
        byte[] bytes = file.getBytes();
        String hash = digest(bytes);
        String docId = "doc_" + digest((kbId + ":" + hash).getBytes(StandardCharsets.UTF_8)).substring(0, 32);
        KnowledgeDocument existing = store.document(docId);
        if (existing != null) return store.register(kbId, docId, request, name, type, bytes.length, existing.getFilePath(), hash);
        Path directory = Path.of(uploadBasePath).toAbsolutePath().normalize().resolve(kbId);
        Files.createDirectories(directory);
        // 使用独立文件名，避免并发上传相互覆盖；事务未登记的原件留待受控清理。
        Path path = directory.resolve(UUID.randomUUID() + "." + type);
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW);
        return store.register(kbId, docId, request, name, type, bytes.length, path.toString(), hash);
    }

    public void deleteDocument(String kbId, String docId) { store.deleteDocument(kbId, docId); }
    public void archiveDocument(String kbId, String docId) { store.archive(kbId, docId, true); }
    public void activateDocument(String kbId, String docId) { store.archive(kbId, docId, false); }
    public KnowledgeDocument reprocessDocument(String kbId, String docId) { return store.reprocess(kbId, docId); }
    public List<KnowledgeDocumentChunk> listChunks(String docId) { return store.chunks(docId); }

    public static String validateFile(String name, long size, long maxSize) {
        if (size <= 0 || size > maxSize) throw new IllegalArgumentException("文件为空或超过大小限制");
        String type = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (!List.of("pdf", "md", "markdown", "txt").contains(type)) throw new IllegalArgumentException("仅支持 PDF、Markdown 和文本");
        return type;
    }

    private String digest(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
}
