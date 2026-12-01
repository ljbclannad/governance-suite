package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.lx.governance.knowledgebase.dto.CreateKnowledgeBaseRequest;
import com.lx.governance.knowledgebase.service.VectorStoreService;
import io.milvus.client.MilvusServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import com.lx.governance.knowledgebase.mapper.KnowledgeBaseMapper;
import com.lx.governance.knowledgebase.mapper.KnowledgeDocumentMapper;
import com.lx.governance.knowledgebase.mapper.KnowledgeDocumentChunkMapper;
import com.lx.governance.knowledgebase.mapper.KnowledgeDocumentParseResultMapper;

import static org.junit.jupiter.api.Assertions.*;

/** 使用本地内存数据源启动完整应用装配，禁用发现、后台任务和外部依赖探测。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.datasource.url=jdbc:h2:mem:ragflow-wiring;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.bootstrap.enabled=false",
        "spring.cloud.discovery.enabled=false",
        "knowledge-base.ragflow.worker-enabled=false",
        "management.health.redis.enabled=false"
})
class RagflowApplicationWiringTest {
    @Autowired private ApplicationContext context;
    @Autowired private ObjectMapper mapper;

    @Test void allPersistenceMappingsMatchFreshSchema() throws Exception {
        RagflowFixture.initializeSchema(context.getBean(JdbcTemplate.class));
        assertTrue(context.getBean(KnowledgeBaseMapper.class).selectList(null).isEmpty());
        assertTrue(context.getBean(KnowledgeDocumentMapper.class).selectList(null).isEmpty());
        assertTrue(context.getBean(KnowledgeDocumentChunkMapper.class).selectList(null).isEmpty());
        assertTrue(context.getBean(KnowledgeDocumentParseResultMapper.class).selectList(null).isEmpty());
    }

    @Test void applicationUsesRagflowWithoutMilvusBeansOrLegacyCreateParameters() {
        assertNotNull(context.getBean(RagflowSearchService.class));
        assertNotNull(context.getBean(RagflowSyncWorker.class));
        assertTrue(context.getBeansOfType(VectorStoreService.class).isEmpty());
        assertTrue(context.getBeansOfType(MilvusServiceClient.class).isEmpty());
        assertFalse(context.getBean(RagflowProperties.class).isWorkerEnabled());
        assertThrows(UnrecognizedPropertyException.class, () -> mapper.readValue(
                "{\"requestKey\":\"synthetic\",\"name\":\"合成测试\",\"chunkSize\":500}",
                CreateKnowledgeBaseRequest.class));
    }
}
