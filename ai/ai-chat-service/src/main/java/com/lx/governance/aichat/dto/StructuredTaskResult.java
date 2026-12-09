package com.lx.governance.aichat.dto;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class StructuredTaskResult {
    @Builder.Default
    private List<String> uncertainties = new ArrayList<>();
    @Builder.Default
    private Map<String, Object> extra = new LinkedHashMap<>();

    @JsonAnySetter
    public void putExtra(String key, Object value) { extra.put(key, value); }
    @JsonAnyGetter
    public Map<String, Object> getExtra() { return extra; }
}
