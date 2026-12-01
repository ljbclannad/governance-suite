#!/usr/bin/env python3
"""离线核对初始化定义、MyBatis-Plus 实体及 XML Mapper 的列映射，不连接数据库。"""
import re
import xml.etree.ElementTree as ET
from pathlib import Path
from generate_init import AI_ROOT, SOURCES, render


def snake(name):
    return re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower()


def fields(java):
    java = re.sub(r"/\*.*?\*/|//[^\n]*", "", java, flags=re.S)
    result = set()
    for match in re.finditer(r"((?:\s*@[^;]+?)?)\s*private\s+(?!static\b)[\w<>., ?]+\s+(\w+)\s*(?:=[^;]*)?;", java):
        annotations, name = match.groups()
        if re.search(r"exist\s*=\s*false", annotations):
            continue
        column = re.search(r'@Table(?:Field|Id)\([^)]*(?:value\s*=\s*)?"(\w+)"', annotations)
        result.add(column[1] if column else snake(name))
    return result


def check():
    sql = (AI_ROOT / "init-databases.sql").read_text()
    assert sql == render(), "总入口与模块源漂移"
    executable = re.sub(r"--[^\n]*", "", sql)
    assert not re.search(r"(?:^|;)\s*(?:ALTER|DROP|TRUNCATE|INSERT|UPDATE|DELETE|SOURCE|PREPARE)\b", re.sub(r"'[^']*'", "''", executable), re.I), "初始化混入变更、回填或演示数据"
    assert not re.search(r"CREATE TABLE IF NOT EXISTS", executable, re.I)
    tables = {}
    for match in re.finditer(r"CREATE TABLE\s+`?(\w+)`?\s*\((.*?)\n\)[^;]*;", sql, re.S | re.I):
        name, body = match.groups()
        assert name not in tables, f"重复建表：{name}"
        columns = re.findall(r"^\s*`?(\w+)`?\s+(?:BIGINT|INT|TINYINT|VARCHAR|TEXT|MEDIUMTEXT|LONGTEXT|DECIMAL|DOUBLE|DATETIME|TIMESTAMP|DATE|JSON)\b", body, re.M | re.I)
        assert len(columns) == len(set(columns)), f"重复列：{name}"
        tables[name] = set(columns)
    assert len(tables) == 34, f"预期 34 张表，实际 {len(tables)}"
    checked = 0
    for source in SOURCES:
        module = AI_ROOT / source.split('/')[0]
        if module.name == "sql":
            continue
        for java_path in (module / "src/main/java").rglob("*.java"):
            java = java_path.read_text()
            table = re.search(r'@TableName\("(\w+)"\)', java)
            if table:
                assert table[1] in tables, f"{java_path.name} 缺表 {table[1]}"
                missing = fields(java) - tables[table[1]]
                assert not missing, f"{java_path.name} 缺列 {missing}"
                checked += 1
        for mapper_path in (module / "src/main/resources/mapper").glob("*.xml"):
            xml = ET.parse(mapper_path).getroot()
            text = " ".join(xml.itertext())
            refs = set(re.findall(r"(?:FROM|INTO|UPDATE)\s+(\w+)", text, re.I))
            refs -= {"SET"}
            assert refs <= tables.keys(), f"{mapper_path.name} 缺表 {refs - tables.keys()}"
            columns = {n.get("column") for n in xml.iter() if n.get("column")}
            for node in xml.iter():
                class_name = node.get("resultType") or (node.get("type") if node.tag == "resultMap" else None)
                if class_name:
                    path = module / "src/main/java" / (class_name.replace('.', '/') + '.java')
                    if path.exists():
                        columns |= fields(path.read_text())
            available = set().union(*(tables[t] for t in refs))
            assert columns <= available, f"{mapper_path.name} 缺映射列 {columns - available}"
            checked += 1
    print(f"离线结构检查通过：{len(tables)} 张表，{checked} 个实体／Mapper，未发现迁移或演示数据语句")


if __name__ == "__main__":
    check()
