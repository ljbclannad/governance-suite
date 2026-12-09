package com.lx.governance.agentplatform.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 平台上下文字段。
 * <p>
 * 单个字段会标注来源域和可见性，方便裁剪与脱敏。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PlatformContextField {

    /** 字段键。 */
    private String fieldKey;

    /** 所属领域。 */
    private PlatformContextDomain domain;

    /** 可见性。 */
    private PlatformContextVisibility visibility;

    /** 来源描述。 */
    private String source;

    /** 字段值。 */
    private Object value;
}
