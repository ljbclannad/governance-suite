package com.lx.governance.aichat.degradation;

import lombok.Getter;

@Getter
public enum DegradationLevel {
    NORMAL(0, "正常服务", "完整功能：记忆检索 + 完整上下文 + 实时推荐"),
    LIGHT(1, "轻度降级", "关闭相似对话推荐，保留记忆检索和上下文"),
    MEDIUM(2, "中度降级", "关闭记忆检索，保留会话上下文和对话历史"),
    HEAVY(3, "重度降级", "仅保留最近2轮对话历史，关闭记忆和推荐"),
    CRITICAL(4, "极限降级", "无上下文，仅基础问答，使用缓存响应"),
    CIRCUIT_BREAK(5, "熔断", "服务暂时不可用，返回友好提示");

    private final int level;
    private final String name;
    private final String description;

    DegradationLevel(int level, String name, String description) {
        this.level = level;
        this.name = name;
        this.description = description;
    }

    public boolean isMoreSevereThan(DegradationLevel other) { return this.level > other.level; }
    public boolean isDegraded() { return this.level > NORMAL.level; }
}
