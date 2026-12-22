-- 결제·정산·환불·페널티를 관리자가 어떻게 판정했는지 남긴다(AP-REC-001).
-- 정본: docs/erd/getit-erd.md §3.37. target은 네 테이블을 가리키는 다형 참조라 FK를 두지 않는다.
CREATE TABLE `admin_reconciliation_audit` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT,
    `admin_id`    BIGINT       NOT NULL,
    `target_type` VARCHAR(20)  NOT NULL,
    `target_id`   BIGINT       NOT NULL,
    `decision`    VARCHAR(20)  NOT NULL,
    `note`        VARCHAR(500) NOT NULL,
    `decided_at`  DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    KEY `ix_admin_reconciliation_audit_target` (`target_type`, `target_id`, `decided_at`),
    KEY `ix_admin_reconciliation_audit_admin` (`admin_id`, `decided_at`),
    CONSTRAINT `fk_admin_reconciliation_audit_admin` FOREIGN KEY (`admin_id`) REFERENCES `user` (`id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
