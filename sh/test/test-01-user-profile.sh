#!/bin/bash
set -euo pipefail
: "${AI_CONTEXT_SERVICE_TOKEN:?请先设置内部查询凭据 AI_CONTEXT_SERVICE_TOKEN}"

echo "测试 1: 用户画像 HTTP 查询（请使用隔离测试环境）"
python3 << 'PYEOF'
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

base = os.environ.get('USER_PROFILE_SERVICE_BASE_URL', 'http://localhost:8101').rstrip('/')
patient = urllib.parse.quote(os.environ.get('AI_TEST_CUSTOMER_ID', 'test-customer-001'), safe='')
request = urllib.request.Request(base + '/internal/profiles/' + patient, headers={
    'X-AI-Context-Token': os.environ['AI_CONTEXT_SERVICE_TOKEN'],
    'X-Correlation-Id': 'synthetic-profile-query-test',
})
try:
    with urllib.request.urlopen(request, timeout=10) as response:
        result = json.load(response)
    if result.get('success') is not True or result.get('data') is None:
        sys.exit('画像查询未返回有效结果，请检查合成测试用户是否已初始化')
    print('画像 HTTP 查询成功')
except (urllib.error.URLError, TimeoutError, ValueError) as error:
    sys.exit('画像 HTTP 查询失败: ' + str(error))
PYEOF
