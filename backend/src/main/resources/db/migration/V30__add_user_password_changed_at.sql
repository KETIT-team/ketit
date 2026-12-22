-- ACC-AUTH-008: 비밀번호를 재설정한 시각.
-- 액세스 토큰은 만료까지 폐기할 수 없다(ACC-AUTH-005). 재설정 전에 받은 토큰으로 푸시 구독을 다시 등록하면 토큰이
-- 만료된 뒤에도 알림이 계속 나가므로, 이 시각보다 먼저 발급된 토큰의 구독 등록을 거절한다.
ALTER TABLE `user`
    ADD COLUMN `password_changed_at` DATETIME(6) NULL DEFAULT NULL AFTER `password_hash`;
