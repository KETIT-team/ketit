#!/usr/bin/env python3
"""CI가 무엇을 돌릴지 정한다(.github/workflows/ci.yml의 '변경 범위' 잡).

입력: 표준 입력으로 바뀐 파일 목록. 한 줄에 "<상태>\t<경로>"이고 상태는 GitHub API 값이다
(added·modified·removed·renamed …). 목록을 얻지 못했으면 --all을 준다.
출력: GITHUB_OUTPUT 형식(key=value)으로 표준 출력에 쓴다. 판정 이유는 표준 오류로 남긴다.

규칙
- 공통: docs/·*.md와 테스트·빌드가 읽지 않는 파일(IGNORED — Jenkinsfile·deploy/·backend/.env.example 등)만
  바뀌면 아무것도 돌리지 않는다. 그 밖에 frontend/·backend/ 밖의 파일(.github/ 등)이 바뀌면 둘 다 전체를 돈다.
- PR(--event pull_request)은 바뀐 쪽과 관련된 것만 돈다. 놓친 회귀는 병합 직후 push 실행(전체)이 잡는다.
  - 프론트: frontend/src/ 아래(src/test/ 제외)만 바뀌었고 지우거나 옮긴 파일이 없으면 `vitest related`로
    관련 테스트만 돈다. 지운 파일을 쓰던 테스트는 관련 목록에 안 잡히므로 그때는 전체를 돈다.
  - 백엔드: com.getit.<패키지> 아래만 바뀌었으면 그 패키지와, 그 패키지를 직접 import하는 패키지의
    테스트만 돈다. 패키지끼리 순환 참조가 있어 전이적으로 따라가면 늘 전체가 되므로 한 단계만 본다.
    common·contract(대부분이 쓴다)나 리소스·마이그레이션·빌드 파일이 바뀌면 전체를 돈다.
  - 느린 테스트(@Tag("slow"))는 PR에서 빼고 push에서만 돈다.
- push는 늘 전체를 돈다(느린 테스트 포함).
"""
import argparse
import json
import pathlib
import re
import sys

BACKEND_SRC = pathlib.Path(__file__).resolve().parent.parent / "src"
SHARED_PACKAGES = {"common", "contract"}
# 직접 쓰는 패키지까지 넓혔을 때 이 수를 넘으면 나눠 돌리는 전체 실행이 더 빠르다.
MAX_SCOPED_PACKAGES = 6
FULL_FRONTEND_SHARDS = 3
# 테스트·빌드가 읽지 않아 바뀌어도 테스트 결과가 같은 파일. docs/·*.md처럼 판정에서 뺀다. 새로 넣을 때는
# 테스트 소스·build.gradle·vite 설정이 그 경로를 읽지 않는지 먼저 확인한다(.github/·리소스·빌드 설정은 넣지 않는다).
# 근거: 병합된 MR 466건을 다시 판정하니 백엔드가 돈 194건 중 전체가 70%였고, 이 목록을 빼면 51%였다(2026-12-19).
IGNORED = re.compile(
    r"^(Jenkinsfile|Makefile$|tools/|deploy/|assets/|\.agents/|skills-lock\.json|getit\.html|\.gitignore$"
    r"|backend/(\.env\.example|Dockerfile|\.dockerignore|docker-compose\.yml|\.gitattributes|\.gitignore)$"
    r"|frontend/(design|qa|verification)/)"
)
BACKEND_GROUPS = ["mq-chat", "notify-account", "rest"]


def log(message):
    print(message, file=sys.stderr)


def direct_users(packages):
    """packages를 import하는 패키지(main·test 소스 모두)."""
    users = set()
    pattern = re.compile(r"\bcom\.getit\.(" + "|".join(map(re.escape, packages)) + r")\.")
    for root in ("main", "test"):
        base = BACKEND_SRC / root / "java" / "com" / "getit"
        for java in base.rglob("*.java"):
            parts = java.relative_to(base).parts
            if len(parts) < 2:
                continue
            if pattern.search(java.read_text(encoding="utf-8")):
                users.add(parts[0])
    return users - set(packages)


def backend_scope(files):
    """None이면 전체, 집합이면 그 패키지만."""
    changed = set()
    for path in files:
        m = re.match(r"backend/src/(main|test)/java/com/getit/([a-z]+)/", path)
        if not m or m.group(2) in SHARED_PACKAGES:
            log(f"백엔드 전체: {path}")
            return None
        changed.add(m.group(2))
    scope = changed | direct_users(sorted(changed))
    log(f"백엔드 바뀐 패키지 {sorted(changed)} → 직접 쓰는 곳 포함 {sorted(scope)}")
    if len(scope) > MAX_SCOPED_PACKAGES:
        log(f"백엔드 전체: 범위가 {len(scope)}개로 {MAX_SCOPED_PACKAGES}개를 넘는다")
        return None
    return scope


def frontend_related(entries):
    """관련 테스트만 돌릴 파일 목록(frontend/ 기준 상대 경로). None이면 전체."""
    files = []
    for status, path in entries:
        if status in ("removed", "renamed"):
            log(f"프론트 전체: 지우거나 옮긴 파일 {path}")
            return None
        if not path.startswith("frontend/src/") or path.startswith("frontend/src/test/"):
            log(f"프론트 전체: {path}")
            return None
        files.append(path[len("frontend/"):])
    return files


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--event", required=True)
    parser.add_argument("--all", action="store_true", help="변경 목록을 얻지 못했다")
    args = parser.parse_args()

    entries = []
    if not args.all:
        for line in sys.stdin:
            line = line.rstrip("\n")
            if line:
                status, _, path = line.partition("\t")
                entries.append((status, path))
    pr = args.event == "pull_request"

    code = [(s, p) for s, p in entries
            if not (p.startswith("docs/") or p.endswith(".md") or IGNORED.match(p))]
    other = [p for _, p in code if not p.startswith(("frontend/", "backend/"))]
    everything = args.all or not entries or bool(other)
    if args.all or not entries:
        log("변경 목록이 없어 전체를 돈다")
    elif other:
        log("양쪽에 걸리는 파일: " + ", ".join(other[:20]))
    fe = [(s, p) for s, p in code if p.startswith("frontend/")]
    be = [p for _, p in code if p.startswith("backend/")]

    # 프론트. 파일 이름은 명령에 넣지 않고 frontend_files(JSON)로 따로 넘긴다 — 워크플로가 환경
    # 변수로 받아 xargs로 넘기므로 셸이 해석하지 않는다.
    related = None
    if everything or fe:
        related = frontend_related(fe) if (pr and not everything) else None
        if related:
            fe_matrix = [{"name": "관련", "shard": ""}]
        else:
            fe_matrix = [{"name": f"{i}/{FULL_FRONTEND_SHARDS}", "shard": f"{i}/{FULL_FRONTEND_SHARDS}"}
                         for i in range(1, FULL_FRONTEND_SHARDS + 1)]
    else:
        fe_matrix = []

    # 백엔드
    slow = "" if not pr else " -PskipSlow"
    if everything or be:
        scope = backend_scope(be) if (pr and not everything) else None
        if scope:
            packages = ",".join(sorted(scope))
            be_matrix = [{"group": "pr-scope", "args": f"-PtestPackages={packages}{slow} bootJar"}]
        else:
            be_matrix = [{"group": g, "args": f"-PtestGroup={g}{slow}" + (" bootJar" if g == "rest" else "")}
                         for g in BACKEND_GROUPS]
    else:
        be_matrix = []

    log(f"프론트 잡 {len(fe_matrix)}개, 백엔드 잡 {len(be_matrix)}개, 느린 테스트 {'제외' if pr else '포함'}")
    print(f"frontend={'true' if fe_matrix else 'false'}")
    print(f"frontend_matrix={json.dumps(fe_matrix, ensure_ascii=False)}")
    print(f"frontend_files={json.dumps(related or [], ensure_ascii=False)}")
    print(f"backend={'true' if be_matrix else 'false'}")
    print(f"backend_matrix={json.dumps(be_matrix, ensure_ascii=False)}")


if __name__ == "__main__":
    main()
