-- 마지막 이체 실패의 제공자 거절 코드(AP-ORDER-004·AP-ORDER-008).
-- 누가 재시도를 촉발하는지가 이 코드로 갈린다. 상대 계좌측(A1003)은 판매자가 계좌를 다시 인증한 뒤,
-- 그 밖의 실행 전 거절(잔액 부족·한도 등)은 정산 복구 서비스가 지수 백오프로 다시 보낸다.
-- 코드가 없던 FAILED(관리자 확정, 분쟁 환불로 닫은 정산)는 NULL이다.
ALTER TABLE `settlement`
    ADD COLUMN `failure_code` VARCHAR(10) NULL AFTER `provider_request_started_at`;
