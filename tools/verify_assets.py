#!/usr/bin/env python3
"""出包前核对：Toolkit.ASSETS 里的 13 个资产文件存在且 SHA-256 与硬编码一致。
资产来自上游 17.3.5.8 构建，一个字节都不能变，否则 App 运行时 install 阶段会拒绝。"""
import hashlib
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TOOLKIT = os.path.join(ROOT, 'app/src/main/java/com/x100s/temproot/Toolkit.java')
ASSET_DIR = os.path.join(ROOT, 'app/src/main/assets')

s = open(TOOLKIT, encoding='utf-8').read()
block = s.split('private static final String[][] ASSETS = {')[1].split('};')[0]
rows = re.findall(r'\{"([^"]+)",\s*Paths\.\w+,\s*"(\d+)",\s*"([0-9a-f]{64})"\}', block)
assert len(rows) == 13, f'ASSETS 条目数异常: {len(rows)}'

bad = []
for name, mode, expect in rows:
    p = os.path.join(ASSET_DIR, name)
    if not os.path.isfile(p):
        bad.append(f'缺失 {name}')
        continue
    got = hashlib.sha256(open(p, 'rb').read()).hexdigest()
    if got != expect:
        bad.append(f'哈希不符 {name}: {got} != {expect}')
    else:
        print(f'  OK  {mode}  {got[:16]}…  {name}')

# 内核串与 vermagic 尾串必须与目标机一致
assert 'static final String RELEASE = "6.1.172-android14-11-maybe-dirty";' in s, 'RELEASE 被改动'
assert 'modversions vivo aarch64' in s, 'vivo vermagic 尾串被改动'
print('内核串 / vermagic 尾串: OK')

if bad:
    for x in bad:
        print('FAIL', x, file=sys.stderr)
    sys.exit(1)
print(f'全部通过：{len(rows)} 个资产逐字节一致')
