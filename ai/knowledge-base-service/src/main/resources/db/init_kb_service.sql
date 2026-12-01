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
