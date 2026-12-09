package com.health.agent.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("patient_profile")
public class PatientProfile {
    @TableId(type = IdType.INPUT)
    private String customerId;
    private String name, gender, chronicDiseases, allergies;
    private Integer age;
    private Double height, currentWeight, targetWeight, bmi;
    private LocalDateTime createdAt, updatedAt;
}
