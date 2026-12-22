# 저장소 전체에 쓰는 명령. 이름만 치면 목록이 나온다.
.DEFAULT_GOAL := help
.PHONY: help check-docs

help: ## 명령 목록
	@grep -hE '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  make %-14s %s\n", $$1, $$2}'

check-docs: ## 문서와 지침 검사
	@python3 tools/test_check_docs.py --quiet
	@python3 tools/check_docs.py
