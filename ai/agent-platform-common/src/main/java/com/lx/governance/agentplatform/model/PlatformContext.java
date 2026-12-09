package com.lx.governance.agentplatform.model;

import java.util.ArrayList;
import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Singular;

/**
 * 平台统一上下文总线载荷。
 * <p>
 * 这是跨服务透传的标准上下文容器，承载会话、主体、证据和工具输出。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PlatformContext {

    /** 上下文结构版本。 */
    private String schemaVersion;

    /** 当前上下文所在的业务通道。 */
    private PlatformContextChannel channel;

    /** 上下文实例标识。 */
    private String contextId;

    /** 对话标识。 */
    private String conversationId;

    /** 患者或用户标识。 */
    private String customerId;

    /** 医生或处理人标识。 */
    private String doctorId;

    /** 已展开的字段列表。 */
    @Singular("field")
    private List<PlatformContextField> fields;

    /** 支撑结论的证据列表。 */
    @Builder.Default
    private List<PlatformContextEvidence> evidences = new ArrayList<>();

    /** 已调用工具的输出记录。 */
    @Builder.Default
    private List<PlatformToolOutput> toolOutputs = new ArrayList<>();
}
