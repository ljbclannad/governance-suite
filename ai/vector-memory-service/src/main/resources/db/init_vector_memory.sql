-- 全新环境初始化：仅建当前结构，不承接旧数据、旧版本或旧异步任务。
-- 目标表必须不存在；不包含演示数据、ALTER、回填或删除操作。
-- 推荐统一执行 ai/init-databases.sql；本文件是对应模块的结构维护源。
CREATE DATABASE IF NOT EXISTS governance DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE governance;

CREATE TABLE `b_ai_group_memory` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `group_id` varchar(64) NOT NULL COMMENT '群组ID',
  `memory_type` varchar(32) NOT NULL COMMENT '记忆类型: SYMPTOM/ALLERGY/MEDICATION/DIET/PREFERENCE/OTHER',
  `memory_key` varchar(128) NOT NULL COMMENT '记忆关键词',
  `memory_content` text NOT NULL COMMENT '记忆内容',
  `embedding_id` varchar(255) DEFAULT NULL COMMENT '向量数据库中的ID',
  `confidence_score` decimal(4,3) DEFAULT NULL COMMENT '置信度分数 0.000-1.000',
  `source_message` text COMMENT '来源消息',
  `extracted_at` datetime DEFAULT NULL COMMENT '提取时间',
  `is_deleted` tinyint DEFAULT '0' COMMENT '逻辑删除: 0=有效, 1=已删除',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_customer_group` (`customer_id`,`group_id`,`is_deleted`),
  KEY `idx_memory_type` (`memory_type`),
  KEY `idx_embedding_id` (`embedding_id`),
    lifecycle_status VARCHAR(32) NOT NULL DEFAULT 'CONFIRMED' COMMENT '生命周期状态',
    retention_policy VARCHAR(64) NULL COMMENT '保留策略',
    expires_at DATETIME NULL COMMENT '过期时间',
    decay_score DECIMAL(5,3) NULL COMMENT '衰减分',
    last_accessed_at DATETIME NULL COMMENT '最后访问时间',
    last_reinforced_at DATETIME NULL COMMENT '最后强化时间',
    source_count INT NOT NULL DEFAULT 1 COMMENT '来源累计次数',
    evidence_count INT NOT NULL DEFAULT 1 COMMENT '证据累计次数',
    conflict_status VARCHAR(32) NULL COMMENT '冲突治理状态',
    superseded_by BIGINT NULL COMMENT '被哪条新记忆覆盖',
    archived_at DATETIME NULL COMMENT '归档时间',
    archive_reason VARCHAR(255) NULL COMMENT '归档原因',
    decision_reason_code VARCHAR(64) NULL COMMENT '转正或治理决策原因码',
    memory_representation VARCHAR(32) NOT NULL DEFAULT 'EVIDENCE' COMMENT '记忆表现形态: EVIDENCE/SUMMARY',
    summary_group_key VARCHAR(128) NULL COMMENT '摘要分组键',
    summary_of_memory_id BIGINT NULL COMMENT '摘要关联的主证据记忆ID'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI群组记忆表';

CREATE TABLE `b_ai_group_memory_candidate` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `group_id` varchar(64) NOT NULL COMMENT '群组ID',
  `memory_type` varchar(32) NOT NULL COMMENT '记忆类型',
  `memory_key` varchar(128) NOT NULL COMMENT '原始记忆键',
  `normalized_key` varchar(128) NOT NULL COMMENT '归一化键',
  `normalized_value` varchar(255) DEFAULT NULL COMMENT '归一化值',
  `polarity` varchar(16) DEFAULT NULL COMMENT '极性: POSITIVE/NEGATIVE/NEUTRAL',
  `memory_content` text NOT NULL COMMENT '记忆内容',
  `confidence_score` decimal(5,3) NOT NULL COMMENT '置信度',
  `status` varchar(16) NOT NULL COMMENT '状态: CANDIDATE/CONFIRMED/REJECTED/CONFLICT',
  `hit_count` int NOT NULL DEFAULT '1' COMMENT '命中次数',
  `source_message` text COMMENT '来源消息',
  `last_seen_at` datetime NOT NULL COMMENT '最后出现时间',
  `reviewed_by` varchar(64) DEFAULT NULL COMMENT '审核人',
  `reviewed_at` datetime DEFAULT NULL COMMENT '审核时间',
  `confirmed_memory_id` bigint DEFAULT NULL COMMENT '已确认正式记忆ID',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_candidate_user_group` (`customer_id`,`group_id`),
  KEY `idx_candidate_status` (`status`),
  KEY `idx_candidate_normalized` (`customer_id`,`group_id`,`normalized_key`,`normalized_value`),
    lifecycle_status VARCHAR(32) NOT NULL DEFAULT 'CANDIDATE' COMMENT '生命周期状态',
    worthiness_score DECIMAL(5,3) NULL COMMENT '长期写入价值分',
    decision_reason_code VARCHAR(64) NULL COMMENT '写入治理决策原因码',
    last_reinforced_at DATETIME NULL COMMENT '最后一次强化时间',
    source_count INT NOT NULL DEFAULT 1 COMMENT '来源累计次数',
    evidence_count INT NOT NULL DEFAULT 1 COMMENT '证据累计次数'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='长期记忆候选表';

CREATE TABLE `b_ai_group_memory_conflict` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `group_id` varchar(64) NOT NULL COMMENT '群组ID',
  `candidate_id` bigint NOT NULL COMMENT '候选记忆ID',
  `conflict_target_type` varchar(16) NOT NULL COMMENT '冲突对象类型: CANDIDATE/CONFIRMED',
  `conflict_target_id` bigint NOT NULL COMMENT '冲突对象ID',
  `conflict_reason` varchar(255) NOT NULL COMMENT '冲突原因',
  `conflict_score` decimal(5,3) NOT NULL COMMENT '冲突分数',
  `resolution_status` varchar(16) NOT NULL DEFAULT 'OPEN' COMMENT '冲突处理状态: OPEN/RESOLVED/REJECTED',
  `resolution_reason` varchar(255) DEFAULT NULL COMMENT '冲突关闭原因',
  `resolution_note` varchar(500) DEFAULT NULL COMMENT '冲突处理备注',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_conflict_candidate` (`candidate_id`),
  KEY `idx_conflict_target` (`conflict_target_type`,`conflict_target_id`),
  KEY `idx_conflict_user_group` (`customer_id`,`group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='长期记忆冲突记录表';

CREATE TABLE `b_ai_group_memory_review_audit` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `candidate_id` bigint NOT NULL COMMENT '候选记忆ID',
  `customer_id` varchar(64) NOT NULL COMMENT '用户ID',
  `group_id` varchar(64) NOT NULL COMMENT '群组ID',
  `action_type` varchar(32) NOT NULL COMMENT '动作类型: CONFIRM/REJECT/ARBITRATE',
  `result_status` varchar(32) NOT NULL COMMENT '结果状态',
  `reviewer` varchar(64) NOT NULL COMMENT '审核人',
  `resolution_reason` varchar(255) DEFAULT NULL COMMENT '关闭原因',
  `remarks` varchar(500) DEFAULT NULL COMMENT '审核备注',
  `related_formal_id` bigint DEFAULT NULL COMMENT '关联正式记忆ID',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_memory_review_candidate` (`candidate_id`),
  KEY `idx_memory_review_user_group` (`customer_id`,`group_id`),
    decision_reason_code VARCHAR(64) NULL COMMENT '审计决策原因码'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='长期记忆审核审计表';

CREATE TABLE b_ai_group_memory_lifecycle_event (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    entity_type VARCHAR(32) NOT NULL COMMENT '实体类型: CANDIDATE/CONFIRMED/JOB/COMPACTION',
    entity_id BIGINT NULL COMMENT '实体ID',
    customer_id VARCHAR(64) NULL COMMENT '用户ID',
    group_id VARCHAR(64) NULL COMMENT '群组ID',
    memory_type VARCHAR(32) NULL COMMENT '记忆类型',
    event_type VARCHAR(64) NOT NULL COMMENT '事件类型',
    lifecycle_status VARCHAR(32) NULL COMMENT '生命周期状态',
    reason_code VARCHAR(64) NULL COMMENT '原因码',
    event_payload VARCHAR(1000) NULL COMMENT '事件补充信息',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_memory_lifecycle_event_entity (entity_type, entity_id),
    INDEX idx_memory_lifecycle_event_user_group (customer_id, group_id),
    INDEX idx_memory_lifecycle_event_type_time (event_type, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='长期记忆生命周期审计事件表';
