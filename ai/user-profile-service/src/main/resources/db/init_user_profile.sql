-- 全新环境初始化：仅建当前结构，不承接旧数据、旧版本或旧异步任务。
-- 目标表必须不存在；不包含演示数据、ALTER、回填或删除操作。
-- 推荐统一执行 ai/init-databases.sql；本文件是对应模块的结构维护源。
CREATE DATABASE IF NOT EXISTS governance DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE governance;

CREATE TABLE `t_customer` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `customer_id` varchar(64) NOT NULL COMMENT '客户ID',
  `name` varchar(128) NOT NULL COMMENT '姓名',
  `age` int DEFAULT NULL COMMENT '年龄',
  `gender` varchar(16) DEFAULT NULL COMMENT '性别: MALE/FEMALE/OTHER',
  `phone` varchar(32) DEFAULT NULL COMMENT '手机号',
  `email` varchar(128) DEFAULT NULL COMMENT '邮箱',
  `is_deleted` tinyint DEFAULT '0' COMMENT '逻辑删除: 0=有效, 1=已删除',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_customer_id` (`customer_id`,`is_deleted`),
  KEY `idx_phone` (`phone`),
  KEY `idx_email` (`email`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='客户基本信息表';

CREATE TABLE `t_health_assessment` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `customer_id` varchar(64) NOT NULL COMMENT '客户ID',
  `bmi` decimal(5,2) DEFAULT NULL COMMENT 'BMI指数',
  `blood_pressure` varchar(32) DEFAULT NULL COMMENT '血压 (格式: 120/80)',
  `blood_sugar` decimal(5,2) DEFAULT NULL COMMENT '血糖 (mmol/L)',
  `assessment_date` date NOT NULL COMMENT '评估日期',
  `health_goals` text COMMENT '健康目标',
  `is_deleted` tinyint DEFAULT '0' COMMENT '逻辑删除: 0=有效, 1=已删除',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_customer_date` (`customer_id`,`assessment_date`,`is_deleted`),
  KEY `idx_assessment_date` (`assessment_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='健康评估表';

CREATE TABLE `b_ai_user_memory` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `memory_type` varchar(32) NOT NULL COMMENT '记忆类型: ALLERGY/CHRONIC_DISEASE/MEDICATION/DIET_RESTRICTION/OTHER',
  `memory_key` varchar(128) NOT NULL COMMENT '记忆关键词',
  `memory_content` text NOT NULL COMMENT '记忆内容',
  `embedding_id` varchar(255) DEFAULT NULL COMMENT '向量数据库中的ID',
  `confidence_score` decimal(4,3) DEFAULT NULL COMMENT '置信度分数 0.000-1.000',
  `source` varchar(64) DEFAULT NULL COMMENT '来源: CHAT/MANUAL/IMPORT',
  `verified` tinyint DEFAULT '0' COMMENT '是否已验证: 0=未验证, 1=已验证',
  `verified_by` varchar(64) DEFAULT NULL COMMENT '验证人ID',
  `verified_at` datetime DEFAULT NULL COMMENT '验证时间',
  `is_deleted` tinyint DEFAULT '0' COMMENT '逻辑删除: 0=有效, 1=已删除',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_customer_type_key` (`customer_id`,`memory_type`,`memory_key`,`is_deleted`),
  KEY `idx_embedding_id` (`embedding_id`),
  KEY `idx_verified` (`verified`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI用户全局记忆表';

CREATE TABLE `b_user_profile_behavior_preference` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `diet_preference` varchar(255) DEFAULT NULL COMMENT '饮食偏好',
  `exercise_frequency` varchar(255) DEFAULT NULL COMMENT '运动频率',
  `check_in_streak` int DEFAULT NULL COMMENT '连续打卡天数',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_behavior_customer` (`customer_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='行为偏好画像表';

CREATE TABLE `b_user_profile_candidate_field` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `field_path` varchar(128) NOT NULL COMMENT '字段路径',
  `normalized_value` varchar(255) NOT NULL COMMENT '归一化值',
  `raw_value` varchar(255) NOT NULL COMMENT '原始值',
  `confidence_score` decimal(5,3) NOT NULL COMMENT '置信度',
  `status` varchar(16) NOT NULL COMMENT '状态: CANDIDATE/CONFIRMED/REJECTED/CONFLICT',
  `hit_count` int NOT NULL DEFAULT '1' COMMENT '命中次数',
  `source` varchar(64) DEFAULT NULL COMMENT '来源',
  `reviewed_by` varchar(64) DEFAULT NULL COMMENT '审核人',
  `reviewed_at` datetime DEFAULT NULL COMMENT '审核时间',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_profile_candidate_customer` (`customer_id`),
  KEY `idx_profile_candidate_field` (`customer_id`,`field_path`),
  KEY `idx_profile_candidate_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户画像候选字段表';

CREATE TABLE `b_user_profile_field_conflict` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `candidate_field_id` bigint NOT NULL COMMENT '候选字段ID',
  `conflict_target_type` varchar(16) NOT NULL COMMENT '冲突目标类型',
  `conflict_target_value` varchar(255) NOT NULL COMMENT '冲突目标值',
  `conflict_reason` varchar(255) NOT NULL COMMENT '冲突原因',
  `resolution_status` varchar(16) NOT NULL DEFAULT 'OPEN' COMMENT '解决状态: OPEN/RESOLVED',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_profile_conflict_candidate` (`candidate_field_id`),
  KEY `idx_profile_conflict_customer` (`customer_id`),
    resolution_reason VARCHAR(255) NULL COMMENT '冲突关闭原因',
    resolution_note VARCHAR(500) NULL COMMENT '冲突处理备注'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户画像字段冲突表';

CREATE TABLE b_user_profile_field_review_audit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    candidate_field_id BIGINT NOT NULL COMMENT '候选字段ID',
    customer_id VARCHAR(64) NOT NULL COMMENT '用户ID',
    field_path VARCHAR(128) NOT NULL COMMENT '字段路径',
    action_type VARCHAR(32) NOT NULL COMMENT '动作类型: CONFIRM/REJECT/ARBITRATE',
    result_status VARCHAR(32) NOT NULL COMMENT '结果状态',
    reviewer VARCHAR(64) NOT NULL COMMENT '审核人',
    resolution_reason VARCHAR(255) NULL COMMENT '关闭原因',
    remarks VARCHAR(500) NULL COMMENT '审核备注',
    related_formal_value VARCHAR(255) NULL COMMENT '关联正式值',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_profile_review_candidate (candidate_field_id),
    INDEX idx_profile_review_customer (customer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='画像字段审核审计表';
