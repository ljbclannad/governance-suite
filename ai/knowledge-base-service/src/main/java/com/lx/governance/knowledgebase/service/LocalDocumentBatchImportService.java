package com.lx.governance.knowledgebase.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.dto.LocalBatchImportItemResult;
import com.lx.governance.knowledgebase.dto.LocalBatchImportRequest;
import com.lx.governance.knowledgebase.dto.LocalBatchImportResponse;
import com.lx.governance.knowledgebase.dto.UploadDocumentRequest;
import com.lx.governance.knowledgebase.ragflow.SourceMetadata;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class LocalDocumentBatchImportService {
    private final DocumentProcessingService documentProcessingService;
    private final MedicalMetadataNormalizer metadataNormalizer;
    private final ObjectMapper objectMapper;
    @Value("${knowledge-base.document.max-file-size:20971520}")
    private long maxFileSize = 20971520;
    private static final Set<String> TEXT_FIELDS = Set.of("path", "title", "businessDomain", "source", "applicableScope",
            "trustLevel", "createdBy", "documentType", "disease", "population", "region", "version", "publishDate", "summary");

    public LocalBatchImportResponse importFromManifest(String kbId, LocalBatchImportRequest request) throws Exception {
        Path manifestPath = Path.of(request.getManifestPath()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(manifestPath)) throw new IllegalArgumentException("manifest 不存在");
        // 先检查完整 JSON 语法，再逐条绑定类型，某条字段错误不会阻断后续条目。
        JsonNode manifest;
        try (InputStream input = Files.newInputStream(manifestPath)) {
            manifest = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(input);
        }
        if (manifest == null || !manifest.isObject() || !manifest.path("documents").isArray())
            throw new IllegalArgumentException("manifest.documents 必须为数组");
        List<LocalBatchImportItemResult> results = new ArrayList<>();
        int imported = 0;
        for (JsonNode node : manifest.get("documents")) {
            var result = LocalBatchImportItemResult.builder().itemIndex(results.size() + 1)
                    .sourcePath(field(node,"path")).title(field(node,"title")).build();
            try {
                LocalDocumentSeedItem item = bindItem(node);
                Path path = resolveSourcePath(manifestPath.getParent(), item.path());
                result.setSourcePath(path.toString());
                if (!Files.isRegularFile(path)) {
                    result.setStatus("FILE_NOT_FOUND"); result.setErrorCode("FILE_NOT_FOUND");
                    result.setErrorMessage("文件不存在或不是普通文件");
                } else {
                    if (!Files.isReadable(path)) throw new IllegalArgumentException("文件不可读");
                    String type = DocumentProcessingService.validateFile(path.getFileName().toString(),Files.size(path),maxFileSize);
                    UploadDocumentRequest upload = prepare(item,path,request);
                    result.setTitle(upload.getTitle()); result.setFileType(type); result.setTags(upload.getTags());
                    result.setSourceMetadata(upload.getSourceMetadata()); result.setBusinessDomain(upload.getBusinessDomain());
                    result.setApplicableScope(upload.getApplicableScope()); result.setTrustLevel(upload.getTrustLevel());
                    if (Boolean.TRUE.equals(request.getDryRun())) {
                        result.setStatus("DRY_RUN");
                    } else {
                        upload.setFile(new ByteArrayMultipartFile("file",path.getFileName().toString(),
                                contentType(type),Files.readAllBytes(path)));
                        var document = documentProcessingService.uploadDocument(kbId,upload);
                        result.setStatus(document.getStatus()); result.setDocId(document.getDocId());
                        imported++;
                    }
                }
            } catch (IllegalArgumentException | JsonProcessingException e) {
                result.setStatus("FAILED"); result.setErrorCode("VALIDATION_FAILED");
                result.setErrorMessage(e instanceof JsonProcessingException ? "条目字段类型无效" : e.getMessage());
                log.warn("本地批量导入条目校验失败: itemIndex={}, errorType={}",result.getItemIndex(),e.getClass().getSimpleName());
            } catch (Exception e) {
                result.setStatus("FAILED"); result.setErrorCode("IMPORT_FAILED");
                result.setErrorMessage("读取文件或登记导入失败，请根据条目序号核对后重试");
                log.error("本地批量导入条目失败: itemIndex={}, errorType={}",result.getItemIndex(),e.getClass().getSimpleName());
            }
            results.add(result);
        }
        return LocalBatchImportResponse.builder().kbId(kbId).manifestPath(manifestPath.toString())
                .dryRun(Boolean.TRUE.equals(request.getDryRun())).totalFiles(results.size())
                .importedDocuments(imported).skippedDocuments(results.size()-imported).items(results).build();
    }

    private LocalDocumentSeedItem bindItem(JsonNode node) throws JsonProcessingException {
        if (!node.isObject()) throw new IllegalArgumentException("条目必须为对象");
        for (String field : TEXT_FIELDS) if (node.hasNonNull(field) && !node.get(field).isTextual())
            throw new IllegalArgumentException("条目文本字段类型无效：" + field);
        if (node.hasNonNull("tags")) {
            if (!node.get("tags").isArray()) throw new IllegalArgumentException("tags 必须为文本数组");
            for (JsonNode tag : node.get("tags")) if (!tag.isTextual()) throw new IllegalArgumentException("tags 必须为文本数组");
        }
        return objectMapper.treeToValue(node,LocalDocumentSeedItem.class);
    }

    private UploadDocumentRequest prepare(LocalDocumentSeedItem item, Path path, LocalBatchImportRequest request) {
        var normalized = metadataNormalizer.normalize(firstNonBlank(item.title(),path.getFileName().toString()),item.tags(),
                firstNonBlank(item.businessDomain(),request.getDefaultBusinessDomain()),item.source(),
                firstNonBlank(item.applicableScope(),request.getDefaultApplicableScope()),
                firstNonBlank(item.trustLevel(),request.getDefaultTrustLevel()),firstNonBlank(item.createdBy(),request.getCreatedBy()),
                item.documentType(),item.disease(),item.population(),item.region(),item.version(),item.publishDate());
        List<String> tags = new ArrayList<>(normalized.getTags());
        if (tags.stream().noneMatch(t -> t.startsWith("source_type:"))) tags.add("source_type:faq");
        UploadDocumentRequest upload = new UploadDocumentRequest();
        upload.setTitle(normalized.getTitle()); upload.setTags(String.join(",",tags));
        upload.setBusinessDomain(normalized.getBusinessDomain()); upload.setSource(normalized.getSource());
        upload.setApplicableScope(normalized.getApplicableScope()); upload.setTrustLevel(normalized.getTrustLevel());
        upload.setCreatedBy(normalized.getCreatedBy());
        upload.setSourceMetadata(item.sourceMetadata() == null ? null : item.sourceMetadata().toString());
        SourceMetadata.normalizeUpload(upload);
        return upload;
    }

    private Path resolveSourcePath(Path directory, String raw) {
        if (raw == null || raw.isBlank() || raw.indexOf('\0') >= 0) throw new IllegalArgumentException("path 必须为有效的文件路径");
        Path path = Path.of(raw);
        return path.isAbsolute() ? path.normalize() : directory.resolve(path).normalize();
    }
    private static String field(JsonNode node, String field) { return node.path(field).isTextual() ? node.path(field).asText() : null; }
    private static String firstNonBlank(String value, String fallback) {
        return value != null && !value.isBlank() ? value.trim() : fallback != null && !fallback.isBlank() ? fallback.trim() : null;
    }
    private static String contentType(String type) {
        return switch (type) {
            case "md", "markdown" -> "text/markdown";
            case "txt" -> "text/plain";
            default -> "application/pdf";
        };
    }
    @JsonIgnoreProperties(ignoreUnknown = true)
    record LocalDocumentSeedItem(String path, String title, List<String> tags, String businessDomain, String source,
                                 String applicableScope, String trustLevel, String createdBy, String documentType,
                                 String disease, String population, String region, String version, String publishDate,
                                 String summary, JsonNode sourceMetadata) { }
}
