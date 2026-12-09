package com.lx.governance.aichat.util;

import java.util.Set;

public class MessageValidator {

    private static final Set<String> GREETINGS = Set.of(
        "你好", "您好", "hi", "hello", "hey", "在吗", "在不在", "在么",
        "哈哈", "呵呵", "嘿嘿", "嗯", "哦", "啊", "哎", "好的", "好", "行", "可以",
        "谢谢", "多谢", "感谢", "再见", "拜拜", "bye", "早", "早上好", "晚安",
        "？", "?", "！", "!"
    );

    public static boolean shouldRetrieveMemoriesByRule(String message) {
        if (message == null || message.trim().isEmpty()) {
            return false;
        }
        String trimmed = message.trim();
        return trimmed.length() >= 3
                && !trimmed.matches("^[0-9\\s\\p{Punct}]+$")
                && !GREETINGS.contains(trimmed.toLowerCase())
                && !trimmed.matches("^[\\p{So}\\p{Cn}\\s]+$")
                && !isRepeatingPattern(trimmed);
    }

    private static boolean isRepeatingPattern(String message) {
        if (message.length() < 4) {
            return false;
        }
        for (int i = 2; i + 1 < message.length(); i += 2) {
            if (!message.regionMatches(0, message, i, 2)) {
                return false;
            }
        }
        return true;
    }
}
