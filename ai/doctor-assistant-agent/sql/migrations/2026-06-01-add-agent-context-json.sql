-- 结构演进参考文件：当前为全新系统，不执行本文件；请使用 ai/init-databases.sql。
ALTER TABLE agent_session
    ADD COLUMN context_json JSON NULL COMMENT '显式状态上下文' AFTER messages_json;
