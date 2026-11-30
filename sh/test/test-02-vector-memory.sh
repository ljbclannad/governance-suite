#!/bin/bash
set -euo pipefail
: "${AI_CONTEXT_SERVICE_TOKEN:?请先设置内部查询凭据 AI_CONTEXT_SERVICE_TOKEN}"

echo "测试 2: 向量记忆服务"
echo "====================="

# 测试记忆提取（通过 RabbitMQ）
echo "发送记忆提取请求..."
python3 << 'PYEOF'
import pika
import json
import uuid
import time

connection = pika.BlockingConnection(pika.ConnectionParameters('localhost'))
channel = connection.channel()

correlation_id = str(uuid.uuid4())

request = {
    "correlationId": correlation_id,
    "groupId": "test-group-001",
    "customerId": "test-customer-001",
    "userMessage": "我最近血压有点高，想控制一下饮食",
    "aiResponse": "建议您减少盐分摄入，多吃蔬菜水果，避免高脂肪食物",
    "timestamp": int(time.time() * 1000)
}

channel.basic_publish(
    exchange='memory.extraction.exchange',
    routing_key='memory.extraction',
    body=json.dumps(request),
    properties=pika.BasicProperties(
        content_type='application/json',
        correlation_id=correlation_id
    )
)

print(f"✓ 已发送记忆提取请求: {correlation_id}")
connection.close()
PYEOF

echo "✓ 记忆提取请求已发送（异步处理）"
echo ""

# 给后台提取留出等待时间，不以此判定任务完成
echo "等待后台记忆提取（不保证 10 秒内完成）..."
sleep 10

# 测试记忆检索，提取仍走 MQ，查询改用 HTTP。
echo "测试记忆 HTTP 检索..."
python3 << 'PYEOF'
import json
import os
import sys
import urllib.error
import urllib.request

base = os.environ.get('VECTOR_MEMORY_SERVICE_BASE_URL', 'http://localhost:8102').rstrip('/')
payload = {
    'groupId': 'test-group-001',
    'customerId': 'test-customer-001',
    'query': '饮食建议',
    'topK': 5,
}
request = urllib.request.Request(base + '/internal/memories/search',
    data=json.dumps(payload).encode('utf-8'), headers={
        'Content-Type': 'application/json',
        'X-AI-Context-Token': os.environ['AI_CONTEXT_SERVICE_TOKEN'],
        'X-Correlation-Id': 'synthetic-memory-query-test',
    })
try:
    with urllib.request.urlopen(request, timeout=10) as response:
        result = json.load(response)
    if result.get('success') is not True or not isinstance(result.get('data'), list):
        sys.exit('记忆查询未返回有效结果')
    print('记忆 HTTP 查询成功，返回条数:', len(result['data']))
    print('本脚本仅验证查询可用；空结果不能证明异步提取已完成')
except (urllib.error.URLError, TimeoutError, ValueError) as error:
    sys.exit('记忆 HTTP 查询失败: ' + str(error))
PYEOF
