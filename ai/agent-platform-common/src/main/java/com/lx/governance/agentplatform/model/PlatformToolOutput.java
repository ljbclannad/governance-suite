package com.lx.governance.agentplatform.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Singular;

/**
 * 平台统一工具输出载荷。
 * <p>
 * 既承载工具结果，也承载对上下文的增量更新和证据。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PlatformToolOutput {

    /** 工具名。 */
    private String toolName;

    /** 人类可读摘要。 */
    private String summary;

    /** 对外可见性。 */
    private PlatformContextVisibility visibility;

    /** 原始数据。 */
    private Object data;

    /** 需要合并进上下文的状态变更。 */
    @Builder.Default
    private Map<String, Object> stateUpdates = new LinkedHashMap<>();

    /** 证据列表。 */
    @Singular("evidence")
    private List<PlatformContextEvidence> evidences;
}
