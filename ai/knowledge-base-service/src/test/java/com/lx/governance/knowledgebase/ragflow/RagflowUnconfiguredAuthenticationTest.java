package com.lx.governance.knowledgebase.ragflow;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 新系统未配置服务身份时拒绝开放业务接口。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:kb-service-unconfigured-auth;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.bootstrap.enabled=false", "spring.cloud.discovery.enabled=false",
        "knowledge-base.ragflow.worker-enabled=false", "management.health.redis.enabled=false",
        "knowledge-base.service-token="
})
@AutoConfigureMockMvc
class RagflowUnconfiguredAuthenticationTest {
    @Autowired private MockMvc mvc;

    @Test void missingServerCredentialDoesNotEnableAnonymousAccess() throws Exception {
        mvc.perform(get("/api/kb/example").header("X-KB-Service-Token", "arbitrary"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_AUTH_NOT_CONFIGURED"));
    }
}
