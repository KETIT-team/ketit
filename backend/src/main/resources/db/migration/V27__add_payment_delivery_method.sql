-- 결제할 때 정해진 거래방식을 남긴다(ESCROW-AMT-001).
-- 남기지 않으면 주문을 만들 때 다시 짐작해야 하고, 사람이 산 결제는 조건이 없어 모두 OTHER로 적혔다.
-- 이미 있는 결제는 무엇을 골랐는지 알 수 없어 NULL로 둔다.
ALTER TABLE `payment`
    ADD COLUMN `delivery_method` VARCHAR(20) NULL AFTER `shipping_fee`;
