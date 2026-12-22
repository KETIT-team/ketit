#!/usr/bin/env python3
"""점검표(docs/verification/money-and-login-checks.md)에 적은 테스트가 실제로 있는지 본다.

    python3 backend/tools/check-test-names.py

테스트 이름을 바꾸거나 지우면 표가 없는 테스트를 가리키게 된다. 없는 이름이 있으면 1로 끝난다.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TABLE = ROOT / "docs/verification/money-and-login-checks.md"

sources = {p.stem: p.read_text(encoding="utf-8") for p in (ROOT / "backend/src/test/java").rglob("*Test.java")}
names = sorted(set(re.findall(r"`(\w+Test)\.(\w+)`", TABLE.read_text(encoding="utf-8"))))
missing = [f"{c}.{m}" for c, m in names if not re.search(rf"\bvoid {m}\(", sources.get(c, ""))]

print(f"테스트 {len(names)}개, 없는 이름 {len(missing)}개")
for name in missing:
    print(" ", name)
sys.exit(1 if missing else 0)
