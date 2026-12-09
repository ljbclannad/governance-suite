package com.lx.governance.aichat.rule;

import com.lx.governance.aichat.config.ProfileCompletionProperties;
import com.lx.governance.aichat.dto.DiagnosisResult;
import com.lx.governance.aichat.dto.RequiredField;
import com.lx.governance.aichat.dto.UserProfileDTO;
import jakarta.annotation.PostConstruct;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

@Slf4j
@Component
public class ProfileCompletionRule {
    @Autowired private ProfileCompletionProperties properties;
    @Autowired private ResourceLoader resourceLoader;
    private RuleConfig ruleConfig;

    @PostConstruct
    public void init() {
        try {
            Resource res = resourceLoader.getResource(properties.getRulesConfig());
            if (!res.exists()) {
                log.warn("规则配置文件不存在: {}, 使用默认规则", properties.getRulesConfig());
                ruleConfig = createDefaultRuleConfig();
                return;
            }
            try (InputStream in = res.getInputStream()) {
                ruleConfig = new Yaml().loadAs(in, RuleConfig.class);
                log.info("成功加载画像补全规则配置: {} 条规则", ruleConfig.getRules().size());
            }
        } catch (Exception e) {
            log.error("加载规则配置失败，使用默认规则", e);
            ruleConfig = createDefaultRuleConfig();
        }
    }

    public List<RequiredField> matchRequiredFields(String intent, String message) {
        if (ruleConfig == null || ruleConfig.getRules() == null) return Collections.emptyList();
        List<RequiredField> exact = ruleConfig.getRules().stream()
                .filter(r -> r.getIntent() != null && r.getIntent().equals(intent))
                .flatMap(r -> r.getRequiredFields().stream()).toList();
        if (!exact.isEmpty() || message == null || message.isEmpty()) return exact;
        String lower = message.toLowerCase();
        return ruleConfig.getRules().stream()
                .filter(r -> r.getKeywords() != null && r.getKeywords().stream().anyMatch(k -> lower.contains(k.toLowerCase())))
                .flatMap(r -> r.getRequiredFields().stream()).toList();
    }

    public boolean isFieldMissing(UserProfileDTO profile, String fieldPath) {
        if (profile == null || fieldPath == null || fieldPath.isEmpty()) return true;
        try {
            Object val = readPath(profile, fieldPath);
            if (val == null) return true;
            if (val instanceof String s) return s.trim().isEmpty();
            if (val instanceof Collection<?> c) return c.isEmpty();
            return val instanceof Map<?, ?> m && m.isEmpty();
        } catch (Exception e) {
            log.warn("检查字段失败: {}", fieldPath, e);
            return true;
        }
    }

    private static Object readPath(Object root, String path) throws IllegalAccessException {
        Object cur = root;
        for (String part : path.split("\\.")) {
            if (cur == null) return null;
            if (cur instanceof Map<?, ?> map) { cur = map.get(part); continue; }
            Field f = findField(cur.getClass(), part);
            if (f == null) return null;
            f.setAccessible(true);
            cur = f.get(cur);
        }
        return cur;
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try { return c.getDeclaredField(name); } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private RuleConfig createDefaultRuleConfig() {
        RequiredField f = new RequiredField();
        f.setPath("basicInfo.age"); f.setName("年龄"); f.setPriority(DiagnosisResult.FieldPriority.MEDIUM); f.setQuestion("请问您的年龄是多少？");
        Rule r = new Rule();
        r.setIntent("健康咨询"); r.setKeywords(List.of("健康", "咨询")); r.setRequiredFields(List.of(f));
        RuleConfig cfg = new RuleConfig();
        cfg.setRules(List.of(r));
        return cfg;
    }

    @Data public static class RuleConfig { private List<Rule> rules; }
    @Data public static class Rule { private String intent; private List<String> keywords; private List<RequiredField> requiredFields; }
}
