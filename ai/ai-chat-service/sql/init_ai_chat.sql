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
