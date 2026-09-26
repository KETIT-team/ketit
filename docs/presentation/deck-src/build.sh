#!/bin/sh
# 덱을 만든다. 출력은 하나다 - docs/presentation/KETIT-최종발표.pptx (22장).
#
# 전에는 정지판(표지 벡터 21장)을 따로 뒀다. GIF가 안 돌 때의 대비책이었는데
# 두 판이 실제로 갈라졌고(축 라벨은 양쪽, 클릭 단계는 한쪽만), GIF가 실패해도
# 표지 1장이 같은 그림의 정지 PNG라 곱게 실패한다. 그래서 2026-09-27에 없앴다.
set -e
cd "$(dirname "$0")"

KETIT_GIF=1 node gen.js
mv -f KETIT-최종발표.pptx ..
python3 anim.py ../KETIT-최종발표.pptx ../KETIT-최종발표.pptx
