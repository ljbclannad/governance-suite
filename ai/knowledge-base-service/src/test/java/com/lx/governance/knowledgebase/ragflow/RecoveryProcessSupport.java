package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.UUID;

/** 两个验收专用进程共用的私有就绪文件与正常退出协议。 */
final class RecoveryProcessSupport {
    private RecoveryProcessSupport() { }

    static String environment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("缺少验收环境变量：" + name);
        return value;
    }

    static void ready(String environmentName, Map<String, Object> metadata) throws Exception {
        Path target = Path.of(environment(environmentName)).toAbsolutePath();
        if (Files.exists(target)) throw new IllegalStateException("就绪文件必须使用本次启动的新路径");
        Path partial = target.resolveSibling(target.getFileName() + ".partial-" + UUID.randomUUID());
        Files.createFile(partial, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(partial, new ObjectMapper().writeValueAsString(metadata), StandardCharsets.UTF_8);
        Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
    }

    static void awaitStop() throws Exception {
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = input.readLine()) != null && !"stop".equals(line.trim())) { /* 只接受 stop 或 EOF。 */ }
    }
}
