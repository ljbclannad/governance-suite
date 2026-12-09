package com.health.agent.vector;

import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.DataType;
import io.milvus.param.ConnectParam;
import io.milvus.param.IndexType;
import io.milvus.param.MetricType;
import io.milvus.param.collection.CreateCollectionParam;
import io.milvus.param.collection.FieldType;
import io.milvus.param.collection.HasCollectionParam;
import io.milvus.param.collection.LoadCollectionParam;
import io.milvus.param.dml.InsertParam;
import io.milvus.param.dml.SearchParam;
import io.milvus.param.index.CreateIndexParam;
import io.milvus.response.SearchResultsWrapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
public class MilvusClient {
    @Value("${milvus.host:localhost}")
    private String host;
    @Value("${milvus.port:19530}")
    private int port;
    @Value("${milvus.collection-name:medical_cases}")
    private String collectionName;
    @Value("${milvus.dimension:768}")
    private int dimension;
    @Value("${milvus.enabled:false}")
    private boolean enabled;

    private MilvusServiceClient client;

    @PostConstruct
    public void init() {
        if (!enabled) {
            log.info("Milvus 未启用，跳过初始化");
            return;
        }
        try {
            client = new MilvusServiceClient(ConnectParam.newBuilder().withHost(host).withPort(port).build());
            log.info("Milvus 连接成功: {}:{}", host, port);
            if (!Boolean.TRUE.equals(client.hasCollection(HasCollectionParam.newBuilder().withCollectionName(collectionName).build()).getData())) {
                createCollection();
                client.createIndex(CreateIndexParam.newBuilder()
                        .withCollectionName(collectionName).withFieldName("embedding")
                        .withIndexType(IndexType.IVF_FLAT).withMetricType(MetricType.L2)
                        .withExtraParam("{\"nlist\":128}").build());
                log.info("Milvus 集合创建成功: {}", collectionName);
            } else {
                log.info("Milvus 集合已存在: {}", collectionName);
            }
            client.loadCollection(LoadCollectionParam.newBuilder().withCollectionName(collectionName).build());
        } catch (Exception e) {
            log.error("Milvus 初始化失败", e);
            enabled = false;
        }
    }

    @PreDestroy
    public void destroy() {
        if (client != null) {
            client.close();
            log.info("Milvus 连接已关闭");
        }
    }

    private void createCollection() {
        List<FieldType> fields = List.of(
                varField("case_id", 64, true),
                varField("customer_id", 64, false),
                varField("description", 2000, false),
                varField("diagnosis", 500, false),
                FieldType.newBuilder().withName("embedding").withDataType(DataType.FloatVector).withDimension(dimension).build());
        client.createCollection(CreateCollectionParam.newBuilder().withCollectionName(collectionName).withFieldTypes(fields).build());
    }

    private FieldType varField(String name, int maxLen, boolean pk) {
        FieldType.Builder b = FieldType.newBuilder().withName(name).withDataType(DataType.VarChar).withMaxLength(maxLen);
        return pk ? b.withPrimaryKey(true).withAutoID(false).build() : b.build();
    }

    public void insert(CaseVector cv) {
        if (!enabled) {
            log.warn("Milvus 未启用，跳过插入操作");
            return;
        }
        try {
            insertRows(List.of(cv));
            log.info("向量插入成功: caseId={}", cv.getCaseId());
        } catch (Exception e) {
            log.error("向量插入失败", e);
        }
    }

    public void batchInsert(List<CaseVector> caseVectors) {
        if (!enabled || caseVectors.isEmpty()) return;
        try {
            insertRows(caseVectors);
            log.info("批量插入向量成功: count={}", caseVectors.size());
        } catch (Exception e) {
            log.error("批量插入向量失败", e);
        }
    }

    private void insertRows(List<CaseVector> rows) {
        List<InsertParam.Field> fields = List.of(
                new InsertParam.Field("case_id", rows.stream().map(CaseVector::getCaseId).toList()),
                new InsertParam.Field("customer_id", rows.stream().map(CaseVector::getCustomerId).toList()),
                new InsertParam.Field("description", rows.stream().map(CaseVector::getDescription).toList()),
                new InsertParam.Field("diagnosis", rows.stream().map(CaseVector::getDiagnosis).toList()),
                new InsertParam.Field("embedding", rows.stream().map(CaseVector::getEmbedding).toList()));
        client.insert(InsertParam.newBuilder().withCollectionName(collectionName).withFields(fields).build());
    }

    public List<CaseVector> search(List<Float> queryVector, int topK) {
        if (!enabled) {
            log.warn("Milvus 未启用，返回空结果");
            return List.of();
        }
        try {
            SearchParam param = SearchParam.newBuilder()
                    .withCollectionName(collectionName).withMetricType(MetricType.L2)
                    .withOutFields(List.of("case_id", "customer_id", "description", "diagnosis"))
                    .withTopK(topK).withVectors(List.of(queryVector))
                    .withVectorFieldName("embedding").withParams("{\"nprobe\":10}").build();
            SearchResultsWrapper wrapper = new SearchResultsWrapper(client.search(param).getData().getResults());
            List<CaseVector> results = new ArrayList<>();
            for (var item : wrapper.getIDScore(0)) {
                CaseVector cv = new CaseVector();
                cv.setCaseId((String) item.get("case_id"));
                cv.setCustomerId((String) item.get("customer_id"));
                cv.setDescription((String) item.get("description"));
                cv.setDiagnosis((String) item.get("diagnosis"));
                cv.setSimilarity(item.getScore());
                results.add(cv);
            }
            log.info("向量搜索成功: topK={}, results={}", topK, results.size());
            return results;
        } catch (Exception e) {
            log.error("向量搜索失败", e);
            return List.of();
        }
    }

    public boolean isEnabled() {
        return enabled && client != null;
    }
}
