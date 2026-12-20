-- PERF-VIEW-002: 인기 순위는 최근 24시간의 조회 기록에서 공연별 회원 수를 센다.
-- 회원 번호가 인덱스에 없으면 기록마다 원본 행을 한 번씩 더 읽으므로 인덱스 끝에 붙인다.
-- 앞의 두 컬럼이 같아 기존 인덱스를 쓰던 조회는 그대로 동작한다.
ALTER TABLE `performance_view`
    DROP INDEX `ix_view_ranking`,
    ADD INDEX `ix_view_ranking` (`viewed_at`, `performance_id`, `user_id`);
