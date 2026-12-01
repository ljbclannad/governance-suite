package com.lx.governance.aichat.acceptance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class ChatRealChainBoundaryTest {
    @Test
    void contextSurvivesIndependentRedisTemplateOperations() {
        var template = new StringRedisTemplate(new ChatRealChainMain.ExternalBoundaries().redisConnectionFactory());
        template.opsForValue().set("context:one", "知识路由", 30, TimeUnit.MINUTES);
        assertEquals("知识路由", template.opsForValue().get("context:one"));
        template.opsForValue().set("context:one", "下一轮", 30, TimeUnit.MINUTES);
        assertEquals("下一轮", template.opsForValue().get("context:one"));
    }
}
