#!/usr/bin/env python3
"""从模块结构维护源生成自包含总入口；--check 只检查漂移，不改文件。"""
import argparse
from pathlib import Path

AI_ROOT = Path(__file__).resolve().parents[1]
SOURCES = (
    "sql/init-ai-common.sql",
    "user-profile-service/src/main/resources/db/init_user_profile.sql",
    "vector-memory-service/src/main/resources/db/init_vector_memory.sql",
    "ai-chat-service/sql/init_ai_chat.sql",
    "knowledge-base-service/src/main/resources/db/init_kb_service.sql",
    "doctor-assistant-agent/sql/schema.sql",
)


def render():
    header = """-- AI 服务体系：全新环境完整初始化入口（自动生成，请修改模块维护源）。
-- 整个系统全新建设：无旧版本兼容、历史数据回填或旧异步任务迁移。
-- 仅包含当前结构，不导入演示数据，不删除或修改已有表；目标表必须不存在。
-- 工作目录 governance-suite：
--   python3 ai/scripts/generate_init.py --check
--   mysql --default-character-set=utf8mb4 -h127.0.0.1 -P3306 -uroot -p < ai/init-databases.sql
-- 不要在本入口之后执行 migrations 或重复执行模块初始化文件。
-- MySQL DDL 不保证整份脚本原子执行；出现错误时停止并核对，不使用 --force。

SET NAMES utf8mb4;
"""
    return header + "".join(
        f"\n-- 结构来源：{name}\n" + (AI_ROOT / name).read_text().strip() + "\n"
        for name in SOURCES
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="仅检查总入口是否与模块源一致")
    args = parser.parse_args()
    target = AI_ROOT / "init-databases.sql"
    generated = render()
    if args.check:
        if not target.exists() or target.read_text() != generated:
            raise SystemExit("总入口与模块源不一致，请运行 python3 ai/scripts/generate_init.py")
        print("总入口与 6 份结构维护源一致")
    else:
        target.write_text(generated)
        print("已生成 ai/init-databases.sql")
