#!/usr/bin/env bash
# build-jar.sh <커밋> <출력 jar>
#
# work/ 아래에 임시 git 워크트리를 만들어 그 커밋을 체크아웃하고, 거기에만 allow-loopback.patch를
# 적용해 bootJar를 만든 뒤 워크트리를 지운다. 호출한 사람의 작업 트리는 건드리지 않는다.
#
# 패치는 PushEndpoints가 http://127.0.0.1(모의 푸시 서버)도 허용하게 한다. 운영 코드에는 우회 설정을
# 두지 않는다는 규칙 때문에 패치 파일로만 추적한다. 이 패치를 backend/에 커밋하지 않는다.
# 출력 jar가 상대 경로면 work/ 아래에 둔다.
set -euo pipefail
[ $# -eq 2 ] || { echo "사용법: build-jar.sh <커밋> <출력 jar>" >&2; exit 2; }
. "$(dirname "$0")/env.sh"
out="$2"; [[ "$out" = /* ]] || out="$LOADTEST_WORK/$out"
patch="$LOADTEST_DIR/allow-loopback.patch"
repo="$(git -C "$LOADTEST_DIR" rev-parse --show-toplevel)"
sha="$(git -C "$repo" rev-parse --verify "$1^{commit}")"
tree="$LOADTEST_WORK/build-$$"

remove_tree() {
  trap '' INT TERM HUP
  [ -e "$tree" ] || return 0
  git -C "$repo" worktree remove --force "$tree" 2>/dev/null || { rm -rf "$tree"; git -C "$repo" worktree prune; }
}
trap remove_tree EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

git -C "$repo" worktree add -q --detach "$tree" "$sha"
git -C "$tree" apply "$patch" || { echo "패치가 이 커밋에 적용되지 않는다: $sha" >&2; exit 1; }
(cd "$tree/backend" && ./gradlew --no-daemon -q bootJar)
mkdir -p "$(dirname "$out")"
cp "$(ls "$tree"/backend/build/libs/*.jar | grep -v -- '-plain\.jar' | head -1)" "$out"
echo "$out (${sha:0:8} + allow-loopback.patch)"
