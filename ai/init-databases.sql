-- AI 服务体系：全新环境完整初始化入口（自动生成，请修改模块维护源）。
-- 整个系统全新建设：无旧版本兼容、历史数据回填或旧异步任务迁移。
-- 仅包含当前结构，不导入演示数据，不删除或修改已有表；目标表必须不存在。
-- 工作目录 governance-suite：
--   python3 ai/scripts/generate_init.py --check
--   mysql --default-character-set=utf8mb4 -h127.0.0.1 -P3306 -uroot -p < ai/init-databases.sql
-- 不要在本入口之后执行 migrations 或重复执行模块初始化文件。
-- MySQL DDL 不保证整份脚本原子执行；出现错误时停止并核对，不使用 --force。

SET NAMES utf8mb4;

-- 结构来源：sql/init-ai-common.sql
-- 全新环境初始化：仅建当前结构，不承接旧数据、旧版本或旧异步任务。
-- 目标表必须不存在；不包含演示数据、ALTER、回填或删除操作。
-- 推荐统一执行 ai/init-databases.sql；本文件是对应模块的结构维护源。
CREATE DATABASE IF NOT EXISTS governance DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE governance;

CREATE TABLE t_dead_letter_message (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    exchange VARCHAR(255) NOT NULL COMMENT '交换机名称',
    routing_key VARCHAR(255) NOT NULL COMMENT '路由键',
    message_body TEXT NOT NULL COMMENT '消息体',
    failure_reason TEXT COMMENT '失败原因',
    retry_count INT DEFAULT 0 COMMENT '重试次数',
    status VARCHAR(20) NOT NULL COMMENT '状态: PENDING, RETRYING, RESOLVED, FAILED',
    created_at DATETIME NOT NULL COMMENT '创建时间',
    updated_at DATETIME NOT NULL COMMENT '更新时间',
    last_retry_at DATETIME COMMENT '最后重试时间',
    INDEX idx_status (status),
    INDEX idx_created_at (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='死信消息表';

-- 结构来源：user-profile-service/src/main/resources/db/init_user_profile.sql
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

-- 结构来源：vector-memory-service/src/main/resources/db/init_vector_memory.sql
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

-- 结构来源：ai-chat-service/sql/init_ai_chat.sql
-- 全新环境初始化：仅建当前结构，不承接旧数据、旧版本或旧异步任务。
-- 目标表必须不存在；不包含演示数据、ALTER、回填或删除操作。
-- 推荐统一执行 ai/init-databases.sql；本文件是对应模块的结构维护源。
CREATE DATABASE IF NOT EXISTS governance DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE governance;

CREATE TABLE ai_chat_conversation_owner (
    conversation_id VARCHAR(128) COLLATE utf8mb4_bin NOT NULL PRIMARY KEY,
    customer_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL COMMENT '会话唯一归属用户'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `t_ai_chat_history` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `customer_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '客户ID',
  `conversation_id` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '会话ID',
  `user_message` text COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '用户消息',
  `ai_response` text COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'AI回复',
  `prompt_tokens` int DEFAULT NULL COMMENT 'Prompt tokens',
  `completion_tokens` int DEFAULT NULL COMMENT 'Completion tokens',
  `total_tokens` int DEFAULT NULL COMMENT 'Total tokens',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `is_deleted` tinyint NOT NULL DEFAULT '0' COMMENT '是否删除（0-未删除，1-已删除）',
  `follow_up_key` varchar(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '随访问答请求去重键',
  `follow_up_confirmed` tinyint NOT NULL DEFAULT '0' COMMENT '是否已确认远端结果',
  `follow_up_received_at` bigint DEFAULT NULL COMMENT '随访问答首次接收时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_follow_up_turn` (`follow_up_key`),
  KEY `idx_customer_conversation` (`customer_id`,`conversation_id`),
  KEY `idx_customer_deleted_time` (`customer_id`,`is_deleted`,`create_time`),
  KEY `idx_conversation_time` (`conversation_id`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI聊天历史表';

-- 结构来源：knowledge-base-service/src/main/resources/db/init_kb_service.sql
-- 全新系统：RAGFlow 知识库结构的唯一维护源。
-- 仅对空的知识库表空间执行一次，不承接旧版本、历史数据或旧异步任务。
-- 不包含 DROP、ALTER、数据回填或业务种子数据。总入口 ai/init-databases.sql 的对应定义须同步。
-- 工作目录 governance-suite；先创建 governance 数据库，再执行：
-- mysql -h127.0.0.1 -P3306 -uroot -p governance < ai/knowledge-base-service/src/main/resources/db/init_kb_service.sql

USE governance;

-- 1. 知识库表
CREATE TABLE knowledge_base (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    kb_id VARCHAR(64) UNIQUE NOT NULL COMMENT '知识库ID',
    name VARCHAR(255) NOT NULL COMMENT '知识库名称',
    description TEXT COMMENT '描述',

    request_key VARCHAR(64) UNIQUE NOT NULL COMMENT '创建请求去重键',
    dataset_id VARCHAR(128) UNIQUE COMMENT 'RAGFlow 数据集',
    sync_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    sync_error VARCHAR(100),

    -- 知识库状态
    status VARCHAR(20) DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DELETED',
    document_count INT DEFAULT 0 COMMENT '当前已发布文档数量',
    chunk_count INT DEFAULT 0 COMMENT '片段数量',

    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    created_by VARCHAR(64) COMMENT '创建者',

    INDEX idx_kb_id (kb_id),
    INDEX idx_status (status),
    INDEX idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库表';

-- 2. 知识文档表
CREATE TABLE knowledge_document (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    kb_id VARCHAR(64) NOT NULL COMMENT '知识库ID',
    doc_id VARCHAR(64) UNIQUE NOT NULL COMMENT '文档ID',

    -- 必填业务元数据
    title VARCHAR(255) NOT NULL COMMENT '标题',
    tags VARCHAR(512) NOT NULL COMMENT '标签，逗号分隔',
    business_domain VARCHAR(128) NOT NULL COMMENT '业务域',
    source VARCHAR(255) NOT NULL COMMENT '来源',
    source_metadata TEXT COMMENT '来源元数据JSON，原文页码从1开始，不接受自报审核状态',
    applicable_scope VARCHAR(255) NOT NULL COMMENT '适用范围',
    trust_level VARCHAR(64) NOT NULL COMMENT '可信级别',

    -- 持久化原件信息
    file_name VARCHAR(255) NOT NULL COMMENT '文件名',
    file_type VARCHAR(20) NOT NULL COMMENT 'pdf/md/markdown/txt',
    file_size BIGINT COMMENT '文件大小(字节)',
    file_path VARCHAR(512) COMMENT '存储路径',
    content_hash VARCHAR(64) COMMENT '文件内容哈希',

    revision BIGINT NOT NULL DEFAULT 1,
    index_revision BIGINT NOT NULL DEFAULT 0,
    remote_document_id VARCHAR(128),
    review_status VARCHAR(32) NOT NULL DEFAULT 'pending',
    invalidated TINYINT(1) NOT NULL DEFAULT 0,

    -- 审核与可见状态
    status VARCHAR(32) DEFAULT 'UPLOADED' COMMENT 'UPLOADED/PROCESSING/READY/ACTIVE/ARCHIVED/DELETED',
    is_active TINYINT(1) DEFAULT 0 COMMENT '是否有效',
    is_archived TINYINT(1) DEFAULT 0 COMMENT '是否归档',

    -- 处理进度与故障记录
    chunk_count INT DEFAULT 0 COMMENT '片段数量',
    process_start_time DATETIME COMMENT '处理开始时间',
    process_end_time DATETIME COMMENT '处理结束时间',
    processing_stage VARCHAR(64) DEFAULT 'PENDING' COMMENT '当前处理阶段',
    processing_progress INT DEFAULT 0 COMMENT '处理进度百分比',
    retry_count INT DEFAULT 0 COMMENT '重试次数',
    last_retry_time DATETIME COMMENT '最近重试时间',
    last_error_stage VARCHAR(64) COMMENT '最近失败阶段',
    error_message TEXT COMMENT '错误信息',

    created_by VARCHAR(64) COMMENT '创建者',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    upload_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '上传时间',

    INDEX idx_kb_id (kb_id),
    INDEX idx_doc_id (doc_id),
    INDEX idx_status (status),
    UNIQUE KEY uk_document_hash (kb_id, content_hash),
    UNIQUE KEY uk_remote_document (kb_id, remote_document_id),
    INDEX idx_active (kb_id, is_active, is_archived),
    INDEX idx_upload_time (upload_time),
    INDEX idx_kb_status (kb_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识文档表';

-- 3. 当前修订解析完成记录
CREATE TABLE knowledge_document_parse_result (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    doc_id VARCHAR(64) UNIQUE NOT NULL COMMENT '文档ID',
    index_revision BIGINT NOT NULL COMMENT '已提交快照的文档修订',
    parse_status VARCHAR(32) NOT NULL DEFAULT 'SUCCESS' COMMENT '快照提交成功；进行中和失败状态见同步任务',
    processed_at DATETIME COMMENT '处理时间',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',

    INDEX idx_doc_id (doc_id),
    INDEX idx_parse_status (parse_status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='当前修订解析完成记录';

-- 4. 文档切片表
CREATE TABLE knowledge_document_chunk (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键ID',
    chunk_id VARCHAR(128) UNIQUE NOT NULL COMMENT '切片ID',
    kb_id VARCHAR(64) NOT NULL COMMENT '知识库ID',
    doc_id VARCHAR(64) NOT NULL COMMENT '文档ID',
    remote_chunk_id VARCHAR(128) NOT NULL,
    index_revision BIGINT NOT NULL DEFAULT 1,
    positions TEXT,
    chunk_index INT NOT NULL COMMENT '切片序号',
    title VARCHAR(255) NOT NULL COMMENT '标题',
    tags VARCHAR(512) NOT NULL COMMENT '标签，逗号分隔',
    business_domain VARCHAR(128) NOT NULL COMMENT '业务域',
    source VARCHAR(255) NOT NULL COMMENT '来源',
    applicable_scope VARCHAR(255) NOT NULL COMMENT '适用范围',
    trust_level VARCHAR(64) NOT NULL COMMENT '可信级别',
    content MEDIUMTEXT NOT NULL COMMENT '切片内容',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',

    INDEX idx_chunk_id (chunk_id),
    INDEX idx_doc_id (doc_id),
    UNIQUE KEY uk_revision_chunk (doc_id, index_revision, remote_chunk_id),
    UNIQUE KEY uk_revision_order (doc_id, index_revision, chunk_index),
    INDEX idx_remote_chunk (kb_id, remote_chunk_id),
    INDEX idx_filter_fields (kb_id, business_domain, source, applicable_scope, trust_level)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档切片表';

-- 新系统运行中产生的持久化同步任务，不承接历史任务。
CREATE TABLE knowledge_sync_job (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    kb_id VARCHAR(64) NOT NULL,
    doc_id VARCHAR(64) NOT NULL DEFAULT '',
    revision BIGINT NOT NULL DEFAULT 0,
    operation VARCHAR(32) NOT NULL,
    phase VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    remote_id VARCHAR(128),
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_run DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    error_code VARCHAR(100),
    UNIQUE KEY uk_sync_target (kb_id, doc_id, revision, operation),
    INDEX idx_sync_due (status, next_run)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RAGFlow 同步任务';

CREATE TABLE knowledge_governance_event (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    kb_id VARCHAR(64) NOT NULL,
    doc_id VARCHAR(64) NOT NULL,
    action VARCHAR(32) NOT NULL,
    review_status VARCHAR(32),
    reviewer VARCHAR(128),
    revision BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_governance_doc (doc_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识审核与失效审计';

-- 结构来源：doctor-assistant-agent/sql/schema.sql
-- 全新环境初始化：仅建当前结构，不承接旧数据、旧版本或旧异步任务。
-- 目标表必须不存在；不包含演示数据、ALTER、回填或删除操作。
-- 推荐统一执行 ai/init-databases.sql；本文件是对应模块的结构维护源。
CREATE DATABASE IF NOT EXISTS doctor_assistant DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE doctor_assistant;

CREATE TABLE agent_session (
    id VARCHAR(64) PRIMARY KEY COMMENT '会话ID',
    conversation_id VARCHAR(128) COMMENT '患者侧会话编号',
    customer_id VARCHAR(64) NOT NULL COMMENT '患者ID',
    doctor_id VARCHAR(64) NOT NULL COMMENT '医生ID',
    goal TEXT NOT NULL COMMENT '任务目标',
    status VARCHAR(16) NOT NULL COMMENT '状态：RUNNING/PAUSED/COMPLETED/FAILED',
    history_json JSON COMMENT '执行历史（Step列表）',
    messages_json JSON COMMENT '对话消息（Message列表）',
    context_json JSON COMMENT '显式状态上下文',
    current_step INT DEFAULT 0 COMMENT '当前步数',
    final_answer TEXT COMMENT '最终答案',
    error_message TEXT COMMENT '错误信息',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    completed_at DATETIME COMMENT '完成时间',
    INDEX idx_review_conversation (customer_id, conversation_id),
    INDEX idx_customer (customer_id),
    INDEX idx_doctor (doctor_id),
    INDEX idx_status (status),
    INDEX idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent会话表';

CREATE TABLE agent_pending_task (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '任务ID',
    agent_session_id VARCHAR(64) NOT NULL COMMENT 'Agent会话ID',
    customer_id VARCHAR(64) NOT NULL COMMENT '患者ID',
    doctor_id VARCHAR(64) NOT NULL COMMENT '医生ID',
    tool_name VARCHAR(64) NOT NULL COMMENT '工具名称',
    tool_description VARCHAR(255) COMMENT '工具描述',
    input_json JSON NOT NULL COMMENT '输入参数',
    reason TEXT COMMENT '执行原因',
    status VARCHAR(16) NOT NULL COMMENT '状态：PENDING/APPROVED/REJECTED',
    review_comment TEXT COMMENT '审核意见',
    reviewed_at DATETIME COMMENT '审核时间',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    expire_at DATETIME COMMENT '过期时间（24小时）',
    INDEX idx_session (agent_session_id),
    INDEX idx_doctor_status (doctor_id, status),
    INDEX idx_expire (expire_at),
    INDEX idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent待确认任务表';

CREATE TABLE agent_follow_up_reminder (
    customer_id VARCHAR(64) NOT NULL,
    request_id VARCHAR(128) NOT NULL,
    conversation_id VARCHAR(128) NOT NULL,
    pending_task_id BIGINT UNIQUE,
    body VARCHAR(255) NOT NULL,
    delivered_at DATETIME(6),
    PRIMARY KEY (customer_id, request_id),
    INDEX idx_follow_up_inbox (customer_id, delivered_at, pending_task_id)
) ENGINE=InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE agent_execution_log (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '日志ID',
    session_id VARCHAR(64) NOT NULL COMMENT '会话ID',
    pending_task_id BIGINT COMMENT '待审批任务ID',
    customer_id VARCHAR(64) NOT NULL COMMENT '患者ID',
    doctor_id VARCHAR(64) NOT NULL COMMENT '医生ID',
    goal TEXT COMMENT '任务目标',
    total_steps INT COMMENT '总步数',
    tokens_used INT COMMENT '消耗Token数',
    latency_ms BIGINT COMMENT '总耗时(ms)',
    result_status VARCHAR(64) COMMENT '结果状态，包含工具重放、访问拒绝与上下文更新等状态码',
    final_answer TEXT COMMENT '最终答案',
    tool_name VARCHAR(64) COMMENT '工具名称',
    tool_input_json JSON COMMENT '工具输入参数',
    tool_output_json JSON COMMENT '工具输出结果',
    approval_status VARCHAR(16) COMMENT '审批状态或风险等级',
    review_comment TEXT COMMENT '审批意见',
    reviewed_at DATETIME COMMENT '审批时间',
    error_message TEXT COMMENT '错误信息',
    execution_history_json JSON COMMENT '执行历史',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_session (session_id),
    INDEX idx_pending_task (pending_task_id),
    INDEX idx_customer (customer_id),
    INDEX idx_doctor (doctor_id),
    INDEX idx_result_status (result_status),
    INDEX idx_approval_status (approval_status),
    INDEX idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent执行日志表';

CREATE TABLE agent_run_strategy_snapshot (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
    run_id VARCHAR(64) NOT NULL COMMENT '平台runId/会话ID',
    session_id VARCHAR(64) COMMENT 'Agent会话ID',
    scene VARCHAR(64) NOT NULL COMMENT '场景标识',
    task_type VARCHAR(64) COMMENT '任务类型',
    prompt_version VARCHAR(64) COMMENT 'Prompt版本',
    selector_version VARCHAR(64) COMMENT 'Selector版本',
    selected_agent_ids_json JSON COMMENT '选中的子Agent列表',
    selection_mode VARCHAR(16) COMMENT '选择模式：SERIAL/PARALLEL',
    tool_catalog_version VARCHAR(64) COMMENT '工具目录版本',
    tool_sequence_json JSON COMMENT '工具调用顺序',
    memory_profile_json JSON COMMENT '记忆摘要',
    memory_retrieval_count INT COMMENT '记忆召回条数',
    memory_rerank_applied TINYINT(1) COMMENT '是否应用rerank',
    degradation_level VARCHAR(16) COMMENT '降级等级',
    parallel_enabled TINYINT(1) COMMENT '是否启用并行',
    fallback_allowed TINYINT(1) COMMENT '是否允许回退',
    timeout_millis INT COMMENT '超时时间(ms)',
    patient_visible_only TINYINT(1) COMMENT '是否仅患者可见安全回复',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_run_id (run_id),
    INDEX idx_scene_task_created (scene, task_type, created_at),
    INDEX idx_created_at (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent运行策略快照表';

CREATE TABLE agent_run_outcome (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
    run_id VARCHAR(64) NOT NULL COMMENT '平台runId/会话ID',
    session_id VARCHAR(64) COMMENT 'Agent会话ID',
    scene VARCHAR(64) NOT NULL COMMENT '场景标识',
    task_type VARCHAR(64) COMMENT '任务类型',
    customer_id VARCHAR(64) COMMENT '患者ID',
    doctor_id VARCHAR(64) COMMENT '医生ID',
    final_status VARCHAR(32) NOT NULL COMMENT '最终运行状态',
    outcome_label VARCHAR(64) NOT NULL COMMENT '结构化结果标签',
    fallback_used TINYINT(1) DEFAULT 0 COMMENT '是否使用回退',
    manual_review_required TINYINT(1) DEFAULT 0 COMMENT '是否要求人工复核',
    manual_override TINYINT(1) DEFAULT 0 COMMENT '是否人工覆盖',
    doctor_accepted TINYINT(1) COMMENT '医生是否接受',
    doctor_rejected TINYINT(1) COMMENT '医生是否拒绝',
    evidence_sufficient TINYINT(1) COMMENT '证据是否充分',
    tool_error_count INT DEFAULT 0 COMMENT '工具错误次数',
    retry_count INT DEFAULT 0 COMMENT '重试次数',
    duration_ms BIGINT COMMENT '执行耗时(ms)',
    error_code VARCHAR(64) COMMENT '错误码',
    error_message VARCHAR(512) COMMENT '错误信息',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_run_id (run_id),
    INDEX idx_scene_task_created (scene, task_type, created_at),
    INDEX idx_outcome_label_created (outcome_label, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent运行结果表';

CREATE TABLE agent_outcome_attribution (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '主键',
    run_id VARCHAR(64) NOT NULL COMMENT '平台runId/会话ID',
    session_id VARCHAR(64) COMMENT 'Agent会话ID',
    scene VARCHAR(64) NOT NULL COMMENT '场景标识',
    task_type VARCHAR(64) COMMENT '任务类型',
    primary_cause VARCHAR(64) NOT NULL COMMENT '主归因原因',
    secondary_causes_json JSON COMMENT '次级原因列表',
    confidence DECIMAL(5,4) COMMENT '归因置信度',
    evidence_summary_json JSON COMMENT '证据摘要',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_attribution_run_id (run_id),
    INDEX idx_attribution_scene_task_created (scene, task_type, created_at),
    INDEX idx_primary_cause_created (primary_cause, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Agent结果归因表';

CREATE TABLE patient_profile (
    customer_id VARCHAR(64) PRIMARY KEY COMMENT '患者ID',
    name VARCHAR(64) NOT NULL COMMENT '姓名',
    age INT COMMENT '年龄',
    gender VARCHAR(8) COMMENT '性别',
    height DECIMAL(5,2) COMMENT '身高(cm)',
    current_weight DECIMAL(5,2) COMMENT '当前体重(kg)',
    target_weight DECIMAL(5,2) COMMENT '目标体重(kg)',
    bmi DECIMAL(5,2) COMMENT 'BMI指数',
    chronic_diseases JSON COMMENT '慢性病列表',
    allergies JSON COMMENT '过敏史',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='患者档案表';

CREATE TABLE weight_record (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '记录ID',
    customer_id VARCHAR(64) NOT NULL COMMENT '患者ID',
    weight DECIMAL(5,2) NOT NULL COMMENT '体重(kg)',
    bmi DECIMAL(5,2) COMMENT 'BMI指数',
    record_date DATE NOT NULL COMMENT '记录日期',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_customer_date (customer_id, record_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='体重记录表';

CREATE TABLE chat_message (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '消息ID',
    customer_id VARCHAR(64) NOT NULL COMMENT '患者ID',
    role VARCHAR(16) NOT NULL COMMENT '角色：USER/ASSISTANT',
    content TEXT NOT NULL COMMENT '消息内容',
    sentiment VARCHAR(16) COMMENT '情感倾向：POSITIVE/NEUTRAL/NEGATIVE',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_customer_created (customer_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='聊天记录表';

CREATE TABLE prescription_record (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '记录ID',
    customer_id VARCHAR(64) NOT NULL COMMENT '患者ID',
    doctor_id VARCHAR(64) NOT NULL COMMENT '医生ID',
    medication VARCHAR(255) COMMENT '药品名称，与当前 PrescriptionRecord 对齐',
    dosage VARCHAR(255) COMMENT '剂量描述',
    duration VARCHAR(255) COMMENT '疗程描述',
    notes TEXT COMMENT '备注',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_customer (customer_id),
    INDEX idx_doctor (doctor_id),
    INDEX idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='处方记录表';

CREATE TABLE follow_up_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    task_id VARCHAR(64) NOT NULL UNIQUE COMMENT '任务编号',
    customer_id VARCHAR(64) NOT NULL COMMENT '患者ID',
    task_description TEXT NOT NULL COMMENT '任务描述',
    due_date DATE NOT NULL COMMENT '截止日期',
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT '状态: PENDING-待处理, COMPLETED-已完成, CANCELLED-已取消',
    created_by VARCHAR(50) NOT NULL COMMENT '创建者: AGENT-AI助手, DOCTOR-医生',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    completed_at TIMESTAMP NULL COMMENT '完成时间',
    notes TEXT COMMENT '备注',
    INDEX idx_customer_id (customer_id),
    INDEX idx_status (status),
    INDEX idx_due_date (due_date),
    INDEX idx_created_at (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='随访任务表';

CREATE TABLE health_knowledge (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    topic VARCHAR(100) NOT NULL COMMENT '主题/关键词',
    category VARCHAR(50) NOT NULL COMMENT '分类: NUTRITION-营养, EXERCISE-运动, DISEASE-疾病, MEDICATION-用药, LIFESTYLE-生活方式',
    title VARCHAR(200) NOT NULL COMMENT '标题',
    content TEXT NOT NULL COMMENT '内容',
    tags JSON COMMENT '标签（JSON数组）',
    source VARCHAR(200) COMMENT '来源',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_topic (topic),
    INDEX idx_category (category),
    FULLTEXT INDEX ft_title_content (title, content)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='健康知识库表';
