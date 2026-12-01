package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RagflowParserConfigurationTest {
    @Test void rawJsonPreservesComponentKeysAndArraysAcrossSpringBinding() throws Exception {
        String raw = """
                {"GeneralChunker:SixApplesFall":{"chunk_token_size":128,"delimiters":["\\n","。"],"enable_children":false}}
                """;
        Map<String, Object> settings = Map.of(
                "knowledge-base.ragflow.parser-config-json", raw);
        RagflowProperties properties = new Binder(new MapConfigurationPropertySource(settings))
                .bind("knowledge-base.ragflow", Bindable.of(RagflowProperties.class)).orElseThrow(AssertionError::new);
        var configuration = new ObjectMapper().readTree(properties.getParserConfigJson());
        assertEquals(128, configuration.path("GeneralChunker:SixApplesFall").path("chunk_token_size").asInt());
        assertEquals(2, configuration.path("GeneralChunker:SixApplesFall").path("delimiters").size());
        assertEquals("\n", configuration.path("GeneralChunker:SixApplesFall").path("delimiters").get(0).asText());
    }
}
