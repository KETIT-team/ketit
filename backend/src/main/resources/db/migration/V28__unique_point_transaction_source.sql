-- 같은 근거로 포인트가 두 번 움직이지 못하게 한다(ESCROW-PT-003·005).
-- ref_id는 reason이 PENALTY_COMPENSATION이면 cancellation_penalty.id, 나머지 둘은 order.id다.
-- 세 사유 모두 근거 하나에 한 번뿐이라 (reason, ref_id)가 곧 멱등키다.
ALTER TABLE `point_transaction`
    ADD UNIQUE KEY `ux_point_transaction_source` (`reason`, `ref_id`);
