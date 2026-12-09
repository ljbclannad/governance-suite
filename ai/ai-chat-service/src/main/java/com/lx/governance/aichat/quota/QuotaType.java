package com.lx.governance.aichat.quota;

import lombok.Getter;

@Getter
public enum QuotaType {
    DAILY("daily", "每日配额"),
    MONTHLY("monthly", "每月配额"),
    TOTAL("total", "总配额");

    private final String code;
    private final String description;

    QuotaType(String code, String description) {
        this.code = code;
        this.description = description;
    }

    public static QuotaType fromCode(String code) {
        for (QuotaType type : values()) {
            if (type.code.equalsIgnoreCase(code)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的配额类型: " + code);
    }
}
