# 저장소 전체에 쓰는 명령. 이름만 치면 목록이 나온다.
.DEFAULT_GOAL := help
.PHONY: help check-docs check-tools load-test-smoke

help: ## 명령 목록
	@grep -hE '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  make %-14s %s\n", $$1, $$2}'

check-docs: ## 문서와 지침 검사
	@python3 tools/test_check_docs.py --quiet
	@python3 tools/check_docs.py

check-tools: ## 도구가 지금 코드와 맞는지 검사
	@git apply --check tools/load-test/allow-loopback.patch
	@for f in tools/load-test/*.sh; do bash -n "$$f" || exit 1; done
	@python3 -c 'import ast,glob; [ast.parse(open(f, encoding="utf-8").read(), f) for f in glob.glob("tools/**/*.py", recursive=True)]'
	@echo "통과  도구"

load-test-smoke: ## 부하 측정 도구 확인(Docker 필요, 약 2분). 자세한 것은 tools/load-test/README.md
	@tools/load-test/run.sh smoke
