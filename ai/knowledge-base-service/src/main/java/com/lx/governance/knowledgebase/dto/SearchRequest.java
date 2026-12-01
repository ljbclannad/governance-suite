package com.lx.governance.knowledgebase.dto;

import lombok.Data;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import java.util.List;
import java.time.LocalDate;
import java.time.DateTimeException;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;

/**
 * 语义检索请求
 */
@Data
public class SearchRequest {

    @NotBlank(message = "查询文本不能为空")
    @Size(max = 2000)
    private String query;

    @Min(value = 1, message = "topK不能小于1")
    @Max(value = 20, message = "topK不能大于20")
    @NotNull
    private Integer topK = 5;

    @DecimalMin(value = "0", message = "相似度阈值不能小于0")
    @DecimalMax(value = "1", message = "相似度阈值不能大于1")
    private Double similarityThreshold;

    /**
     * 是否使用 rerank
     */
    private Boolean rerank = false;

    /**
     * 是否开启混合检索
     */
    private Boolean hybridSearch = true;

    /**
     * 是否开启查询改写
     */
    private Boolean useRewrite = false;

    /**
     * 过滤条件
     */
    private String titleKeyword;

    private String publisher;

    private String section;

    private List<String> contentTypes;

    /** 显式开启时，优先保留不同文档的完整证据；不增加远端调用。 */
    private Boolean diversifyDocuments = false;

    private List<String> tags;

    private String retrievalProfile;

    private List<String> documentTypes;

    private List<String> diseases;

    private List<String> populations;

    private List<String> regions;

    private List<String> sourceTypes;

    private String version;

    private String publishDateFrom;

    private String businessDomain;

    private String source;

    private String applicableScope;

    @Pattern(regexp = "HIGH|MEDIUM|LOW")
    private String trustLevel;

    /**
     * 可选的文档ID过滤
     */
    private List<String> docIds;

    @JsonIgnore
    @AssertTrue(message = "publishDateFrom 必须为有效的 yyyy-MM-dd 日期")
    public boolean isPublishDateValid() {
        if (publishDateFrom == null || publishDateFrom.isBlank()) return true;
        try { LocalDate.parse(publishDateFrom); return true; }
        catch (DateTimeException e) { return false; }
    }
}
