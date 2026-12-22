#!/usr/bin/env python3
"""문서와 지침을 검사한다. 저장소 루트에서 `make check-docs`로 돌리고 CI도 같은 것을 돌린다.

- 요구사항: ID마다 AC- 행이 하나씩 있고 중복이 없다
- API: 엔드포인트가 한 번씩만 적혀 있고, 컨트롤러와 명세가 맞는다(backend/tools/api-diff.py)
- 규범 문서에 결정하지 않은 말이 없다
- 돈·로그인 점검표가 가리키는 테스트가 있다(backend/tools/check-test-names.py)
- 지침(CLAUDE.md): 길이 상한, 바뀐 경위(날짜·이슈 번호), 세면 바뀌는 숫자, 기간을 이유로 든 문장, 없는 경로
"""
import collections
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
# 매 세션 통째로 읽히는 파일이라 길어지면 중요한 규칙이 묻힌다. 넘으면 기능 README로 옮긴다.
GUIDE_LIMIT = 8000
NORMATIVE = ("requirements", "api", "erd", "sequences", "integrations", "conventions", "decisions")

REQUIREMENT = re.compile(r"^\| ([A-Z]+-[A-Z]+-\d{3}) \|", re.M)
ACCEPTANCE = re.compile(r"^\| AC-([A-Z]+-[A-Z]+-\d{3}) \|", re.M)
ENDPOINT = re.compile(r"^### ((?:GET|POST|PATCH|PUT|DELETE) /api/\S*)", re.M)
UNDECIDED = re.compile(r"TB[D]|TO[D]O|미[정]|추후 [결]정")
HISTORY = [
    # 파일 이름에 든 날짜(2026-12-05-design.md)는 경로이므로 뺀다.
    (re.compile(r"(?<!\d)20\d\d-\d\d-\d\d(?![-\d])"), "날짜"),
    (re.compile(r"\bS15P\w+-\d+"), "이슈 번호"),
    (re.compile(r"(?<![\w`&])#\d{1,4}(?![0-9A-Fa-f])"), "PR·이슈 번호"),
]
STALE_COUNT = re.compile(r"(?:테스트|라우트|컴포넌트|클래스|엔드포인트)(?: 파일)? [\d,]+개")
TIME_EXCUSE = re.compile(r"시간이 없|\d+주 (?:안에|데모|일정)|데모(?:라서|이므로| 규모)")
LINK = re.compile(r"\]\(([^)#\s]+)")
CODE_PATH = re.compile(r"`([\w.@-]+(?:/[\w.@-]+)+/?)`")


def read(path):
    return path.read_text(encoding="utf-8")


def check_requirements(root):
    problems = []
    for file in sorted((root / "docs/requirements").glob("*.md")):
        text = read(file)
        rules = collections.Counter(REQUIREMENT.findall(text))
        rows = collections.Counter(ACCEPTANCE.findall(text))
        name = file.relative_to(root)
        problems += [f"{name}: {i}에 AC- 행이 없다" for i in sorted(rules.keys() - rows.keys())]
        problems += [f"{name}: AC-{i}가 가리키는 요구사항이 없다" for i in sorted(rows.keys() - rules.keys())]
        problems += [f"{name}: {i}가 {n}번 적혀 있다" for i, n in sorted(rules.items()) if n > 1]
        problems += [f"{name}: AC-{i}가 {n}번 적혀 있다" for i, n in sorted(rows.items()) if n > 1]
    return problems


def check_endpoints(root):
    found = collections.Counter()
    for file in (root / "docs/api").glob("*.md"):
        found.update(ENDPOINT.findall(read(file)))
    return [f"docs/api: {e}가 {n}번 적혀 있다" for e, n in sorted(found.items()) if n > 1]


def check_undecided(root):
    problems = []
    for folder in NORMATIVE:
        for file in sorted((root / "docs" / folder).rglob("*.md")):
            for number, line in enumerate(read(file).split("\n"), 1):
                if match := UNDECIDED.search(line):
                    problems.append(f"{file.relative_to(root)}:{number}: 결정하지 않은 말 '{match.group()}'")
    return problems


def path_exists(root, guide, path):
    folder = (root / guide).parent
    bases = (root, folder, folder / "src", folder / "src/features")
    # `common/Button`처럼 확장자를 뺀 컴포넌트 이름도 받는다.
    return any((base / path).exists() or any((base / path).parent.glob((base / path).name + ".ts*"))
               for base in bases)


def check_guides(root, guides):
    problems = []
    for guide in guides:
        text = read(root / guide)
        if len(text) > GUIDE_LIMIT:
            problems.append(f"{guide}: {len(text):,}글자로 상한 {GUIDE_LIMIT:,}글자를 넘는다."
                            " 한 기능에만 해당하는 규칙을 그 기능의 README로 옮긴다")
        in_block = False
        for number, line in enumerate(text.split("\n"), 1):
            where = f"{guide}:{number}"
            if line.startswith("```"):
                in_block = not in_block
            for pattern, kind in HISTORY:
                if match := pattern.search(line):
                    problems.append(f"{where}: {kind} '{match.group()}'. 경위는 커밋이나 docs/decisions에 둔다")
            if match := STALE_COUNT.search(line):
                problems.append(f"{where}: 세면 바뀌는 숫자 '{match.group()}'")
            if match := TIME_EXCUSE.search(line):
                problems.append(f"{where}: 기간은 이유가 되지 않는다 '{match.group()}'(docs/decisions/0001)")
            if in_block:
                continue
            for path in LINK.findall(line):
                if "://" not in path and not ((root / guide).parent / path).exists():
                    problems.append(f"{where}: 없는 링크 '{path}'")
            for path in CODE_PATH.findall(line):
                if not path_exists(root, guide, path):
                    problems.append(f"{where}: 없는 경로 '{path}'")
    return problems


def run(root, script):
    result = subprocess.run([sys.executable, script], cwd=root, capture_output=True, text=True)
    return [] if result.returncode == 0 else [f"{script} 실패\n{result.stdout}{result.stderr}".rstrip()]


def main():
    guides = subprocess.check_output(["git", "ls-files", "*CLAUDE.md"], cwd=ROOT, text=True).split()
    checks = {
        "요구사항과 인수조건": lambda: check_requirements(ROOT),
        "엔드포인트 중복": lambda: check_endpoints(ROOT),
        "결정하지 않은 말": lambda: check_undecided(ROOT),
        "명세와 구현": lambda: run(ROOT, "backend/tools/api-diff.py"),
        "점검표의 테스트 이름": lambda: run(ROOT, "backend/tools/check-test-names.py"),
        "지침": lambda: check_guides(ROOT, guides),
    }
    failed = False
    for name, check in checks.items():
        problems = check()
        print(f"{'실패' if problems else '통과'}  {name}")
        for problem in problems:
            print(f"      {problem}")
        failed |= bool(problems)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
