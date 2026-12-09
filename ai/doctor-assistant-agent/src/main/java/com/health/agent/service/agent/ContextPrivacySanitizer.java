package com.health.agent.service.agent;

import com.health.agent.config.DoctorSafetyProperties;
import com.health.agent.dto.patient.MemorySnapshot;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class ContextPrivacySanitizer {
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(1\\d{10})(?!\\d)");
    private static final Pattern IDCARD_PATTERN = Pattern.compile("(?<!\\w)(\\d{17}[\\dXx])(?!\\w)");

    private final DoctorSafetyProperties safetyProperties;

    public ContextPrivacySanitizer(DoctorSafetyProperties safetyProperties) {
        this.safetyProperties = safetyProperties != null ? safetyProperties : new DoctorSafetyProperties();
    }

    public Object sanitizeForExposure(String slotKey, Object value) {
        return !isEnabled() || value == null ? value : sanitizeNode(slotKey, value);
    }

    public String sanitizeSummary(String slotKey, String summary) {
        return !isEnabled() || summary == null ? summary : (String) sanitizeNode(slotKey, summary);
    }

    private boolean isEnabled() {
        return safetyProperties.getPrivacy() != null && safetyProperties.getPrivacy().isEnabled();
    }

    private Object sanitizeNode(String key, Object value) {
        if (value == null) return null;
        if (value instanceof MemorySnapshot snap) {
            return MemorySnapshot.builder()
                    .shortTermMemories(sanitizeList("shortTermMemories", snap.getShortTermMemories()))
                    .longTermMemories(sanitizeList("longTermMemories", snap.getLongTermMemories())).build();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), sanitizeNode(String.valueOf(k), v)));
            return out;
        }
        if (value instanceof List<?> list) return sanitizeList(key, list);
        if (value instanceof String text) return sanitizeText(key, text);
        return value;
    }

    private List<Object> sanitizeList(String key, List<?> values) {
        return values == null ? null : values.stream().map(v -> sanitizeNode(key, v)).toList();
    }

    private String sanitizeText(String key, String text) {
        if (text == null || text.isBlank()) return text;
        var p = safetyProperties.getPrivacy();
        String out = text;
        if (matches(key, p.getNameKeys())) out = maskName(out);
        else if (matches(key, p.getPhoneKeys())) out = maskPhone(out);
        else if (matches(key, p.getIdCardKeys())) out = maskIdCard(out);
        else if (matches(key, p.getAddressKeys())) out = out.isBlank() ? out : out.substring(0, Math.min(6, out.length())) + "***";
        out = PHONE_PATTERN.matcher(out).replaceAll(m -> maskPhone(m.group(1)));
        return IDCARD_PATTERN.matcher(out).replaceAll(m -> maskIdCard(m.group(1)));
    }

    private boolean matches(String key, List<String> candidates) {
        return key != null && candidates != null && candidates.stream().anyMatch(c -> c != null && c.equalsIgnoreCase(key));
    }

    private String maskName(String v) {
        if (v == null || v.isBlank()) return v;
        if (v.length() <= 1) return "*";
        return v.length() == 2 ? v.charAt(0) + "*" : v.charAt(0) + "*" + v.charAt(v.length() - 1);
    }

    private String maskPhone(String v) {
        if (v == null || v.length() < 7) return v;
        return (v.length() == 11 && v.chars().allMatch(Character::isDigit))
                ? v.substring(0, 3) + "****" + v.substring(7)
                : v.substring(0, Math.min(3, v.length())) + "****";
    }

    private String maskIdCard(String v) {
        return v == null || v.length() < 8 ? v : v.substring(0, 3) + "***********" + v.substring(v.length() - 4);
    }
}
