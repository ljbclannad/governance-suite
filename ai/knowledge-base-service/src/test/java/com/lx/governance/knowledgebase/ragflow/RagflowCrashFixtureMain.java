package com.lx.governance.knowledgebase.ragflow;

import java.util.Map;

/** 与被强停的知识库 Java 进程独立存活的 RAGFlow HTTP 替身。 */
public final class RagflowCrashFixtureMain {
    public static void main(String[] args) throws Exception {
        try (RagflowCrashControl fixture = new RagflowCrashControl()) {
            Thread shutdown = new Thread(fixture::close, "ragflow-crash-fixture-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
            try {
                RecoveryProcessSupport.ready("AI_TEST_RAGFLOW_CRASH_READY_FILE", Map.of("schemaVersion", 1,
                        "baseUrl", fixture.baseUrl(), "controlUrl", fixture.controlUrl(), "statusUrl", fixture.statusUrl(),
                        "controlToken", fixture.token(), "apiKey", "synthetic-key"));
                System.out.println("RAGFlow 强停验收替身已就绪。");
                RecoveryProcessSupport.awaitStop();
            } finally {
                Runtime.getRuntime().removeShutdownHook(shutdown);
            }
        }
    }
}
