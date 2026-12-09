package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.ChatRequest;
import java.util.concurrent.atomic.AtomicLong;

final class ChatTurnOrder {
    private static final AtomicLong LAST_RECEIVED = new AtomicLong();
    private ChatTurnOrder() {}

    static void begin(ChatRequest request) {
        request.setMessageTimestamp(LAST_RECEIVED.updateAndGet(prev -> Math.max(System.currentTimeMillis(), prev + 1)));
    }
}
