package com.lx.governance.agentplatform.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 平台统一证据记录。
 * <p>
 * 表示支撑上下文结论的一条证据或来源材料。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PlatformContextEvidence {

    /** 证据键。 */
    private String evidenceKey;

    /** 来源。 */
    private String source;

    /** 摘要。 */
    private String summary;

    /** 可见性。 */
    private PlatformContextVisibility visibility;

    /** 原始载荷。 */
    private Object payload;
}
