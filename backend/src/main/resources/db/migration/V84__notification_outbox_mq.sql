-- 알림 MQ 전환(설계 2026-12-05-notification-mq-design §5). 정본은 docs/erd/getit-erd.md §3.31·§3.36이다.
--
-- priority: 클수록 먼저 꺼낸다. 엔터티의 int와 맞추려 TINYINT를 쓰지 않는다.
-- delivery_key: 발송 지시의 영구 식별자. 기존 줄은 UUID()로 채운 뒤 NOT NULL·유니크로 굳힌다.
ALTER TABLE `notification_delivery`
    ADD COLUMN `priority`     INT      NOT NULL DEFAULT 0 AFTER `attempt_count`,
    ADD COLUMN `delivery_key` CHAR(36) NULL AFTER `priority`;

UPDATE `notification_delivery` SET `delivery_key` = UUID() WHERE `delivery_key` IS NULL;

ALTER TABLE `notification_delivery`
    MODIFY COLUMN `delivery_key` CHAR(36) NOT NULL,
    ADD UNIQUE KEY `ux_notification_delivery_key` (`delivery_key`),
    DROP INDEX `ix_notification_delivery_due`,
    ADD KEY `ix_notification_delivery_due` (`abandoned_at`, `priority`, `next_attempt_at`);

-- 문자 한 건의 발송 기록. 상태 컬럼 대신 시각 둘로 표현한다 —
-- completed_at이 비어 있으면 "시작했지만 결과를 모름"이다.
CREATE TABLE `sms_send_attempt` (
    `delivery_key`        CHAR(36)    NOT NULL,
    `user_id`             BIGINT      NOT NULL,
    `started_at`          DATETIME(6) NOT NULL,
    `completed_at`        DATETIME(6) NULL,
    `provider_message_id` VARCHAR(40) NULL,
    `created_at`          DATETIME(6) NOT NULL,
    PRIMARY KEY (`delivery_key`),
    CONSTRAINT `fk_sms_send_attempt_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
