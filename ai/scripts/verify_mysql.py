#!/usr/bin/env python3
"""用独立临时 MySQL 验证全新结构；可由 Java 统一验收入口复用。"""
from check_schema import check
from generate_init import AI_ROOT
from mysql_sandbox import MySqlSandbox


def validate_initialized(sandbox):
    """在刚初始化的空库上验证原生约束；测试写入全部回滚。"""
    def query(sql, success=True):
        result = sandbox.execute(sql, check=success)
        if not success:
            assert result.returncode != 0 and "Duplicate entry" in result.stderr, result.stderr
        return result.stdout.strip()

    version = query("SELECT VERSION();")
    sql = (AI_ROOT / "init-databases.sql").read_text()
    assert query("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema IN ('governance','doctor_assistant');") == "34"
    assert query("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema IN ('governance','doctor_assistant') AND engine <> 'InnoDB';") == "0"
    # 对每个实际列做原生 SELECT；所有业务表必须为空。
    rows = query("SELECT table_schema,table_name,column_name FROM information_schema.columns WHERE table_schema IN ('governance','doctor_assistant') ORDER BY table_schema,table_name,ordinal_position;")
    tables = {}
    for row in rows.splitlines():
        schema, table, column = row.split("\t")
        tables.setdefault((schema, table), []).append(column)
    for (schema, table), columns in tables.items():
        query(f"SELECT {','.join('`'+c+'`' for c in columns)} FROM `{schema}`.`{table}` LIMIT 0;")
        assert query(f"SELECT COUNT(*) FROM `{schema}`.`{table}`;") == "0", table
    query("""USE governance; START TRANSACTION;
        INSERT INTO ai_chat_conversation_owner VALUES ('Case-Key','user-a'),('case-key','user-b');
        ROLLBACK;""")
    query("""USE governance; START TRANSACTION;
        INSERT INTO ai_chat_conversation_owner VALUES ('same-key','user-a');
        INSERT INTO ai_chat_conversation_owner VALUES ('same-key','user-b');""", success=False)
    query("""USE governance; START TRANSACTION;
        INSERT INTO t_ai_chat_history (customer_id,conversation_id,user_message,ai_response,follow_up_key) VALUES ('test','test','合成问题','合成回复','same-turn');
        INSERT INTO t_ai_chat_history (customer_id,conversation_id,user_message,ai_response,follow_up_key) VALUES ('test','test','合成问题','合成回复','same-turn');""", success=False)
    query("""USE doctor_assistant; START TRANSACTION;
        INSERT INTO agent_follow_up_reminder (customer_id,request_id,conversation_id,body) VALUES ('test','same-request','test','合成记录');
        INSERT INTO agent_follow_up_reminder (customer_id,request_id,conversation_id,body) VALUES ('test','same-request','test','合成记录');""", success=False)
    query("""USE doctor_assistant; START TRANSACTION;
        INSERT INTO prescription_record (customer_id,doctor_id,medication,dosage,duration,notes)
        VALUES ('test','test','合成药品','合成剂量','合成疗程','仅验证字段');
        SELECT medication,dosage,duration,notes FROM prescription_record;
        ROLLBACK;""")
    # 状态来自公开执行/审计协议，不能因列宽截断而让重放或参数拒绝本身报数据库异常。
    statuses = ("IDEMPOTENT_REPLAY", "INVALID_TOOL_INPUT", "TOOL_ACCESS_DENIED", "RESUME_CONTEXT_UPDATED")
    for status in statuses:
        stored = query(f"""USE doctor_assistant; START TRANSACTION;
            INSERT INTO agent_execution_log (session_id,customer_id,doctor_id,result_status)
            VALUES ('synthetic-audit-status','synthetic','synthetic','{status}');
            SELECT result_status FROM agent_execution_log WHERE id=LAST_INSERT_ID();
            ROLLBACK;""")
        assert stored == status, "审计状态未完整保存"
    # 模块初始化与总入口互为替代；重复执行应明确失败。
    repeated = sandbox.execute(sql, check=False)
    assert repeated.returncode != 0 and "already exists" in repeated.stderr, repeated.stderr
    for schema, table in tables:
        assert query(f"SELECT COUNT(*) FROM `{schema}`.`{table}`;") == "0", table
    print(f"MySQL {version} 验证通过：34 张空表、InnoDB、大小写归属、请求去重、处方字段、审计状态、事务回滚及重复执行拒绝")



def verify():
    check()
    with MySqlSandbox() as sandbox:
        print(f"隔离验证目录（保留日志，不自动删除）：{sandbox.workspace}", flush=True)
        sandbox.initialize(AI_ROOT / "init-databases.sql")
        validate_initialized(sandbox)


if __name__ == "__main__":
    verify()
