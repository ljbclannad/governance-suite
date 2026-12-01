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
