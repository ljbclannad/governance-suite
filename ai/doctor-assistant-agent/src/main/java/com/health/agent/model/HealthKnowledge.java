package com.health.agent.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("health_knowledge")
public class HealthKnowledge {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String topic, category, title, content, tags, source;
    @TableField(exist = false)
    private String trustLevel, hitReason, applicableScope;
    @TableField(exist = false)
    private Double score;
    @TableField(exist = false)
    private Map<String, Object> metadata;
    private LocalDateTime createdAt, updatedAt;

    public enum CategoryEnum {
        NUTRITION, EXERCISE, DISEASE, MEDICATION, LIFESTYLE
    }
}
