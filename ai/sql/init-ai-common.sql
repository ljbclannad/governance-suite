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
