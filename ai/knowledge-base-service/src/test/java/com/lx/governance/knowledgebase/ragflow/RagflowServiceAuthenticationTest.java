package com.lx.governance.knowledgebase.ragflow;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 通过完整 Spring MVC 入口验证服务身份，拒绝请求不应访问持久化层。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:kb-service-auth;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.bootstrap.enabled=false", "spring.cloud.discovery.enabled=false",
        "knowledge-base.ragflow.worker-enabled=false", "management.health.redis.enabled=false",
        "knowledge-base.service-token=synthetic-service-token"
})
@AutoConfigureMockMvc
class RagflowServiceAuthenticationTest {
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    @Test void missingOrWrongServiceIdentityCannotReadKnowledge() throws Exception {
        mvc.perform(get("/api/kb"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SERVICE_UNAUTHORIZED"));
        mvc.perform(get("/api/kb/example/documents").header("X-KB-Service-Token", "wrong"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SERVICE_UNAUTHORIZED"));
    }

    @Test void pathParametersCannotBypassServiceIdentity() throws Exception {
        mvc.perform(get("/api/kb;pathParameter=synthetic"))
                .andExpect(status().isUnauthorized());
    }

    @Test void healthMetadataRemainsAvailableWithoutBusinessCredentials() throws Exception {
        mvc.perform(get("/actuator/info")).andExpect(status().isOk());
    }

    @Test void configuredServiceIdentityCanCreateKnowledgeBase() throws Exception {
        RagflowFixture.initializeSchema(jdbc);
        mvc.perform(post("/api/kb").header("X-KB-Service-Token", "synthetic-service-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestKey\":\"synthetic-auth-request\",\"name\":\"合成身份验收\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.kbId").isNotEmpty());
    }
}
