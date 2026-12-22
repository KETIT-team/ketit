-- 인증된 번호는 계정 하나에만 속한다(ACC-PHONE-003). 지금까지는 "이미 있나"를 먼저 조회해서만 막아, 가입과 번호
-- 교체가 동시에 같은 번호를 인증하면 둘 다 통과했다. 그러면 번호만으로 회원을 찾는 비밀번호 재설정이 깨진다.
-- 미인증 번호는 여러 계정에 같을 수 있어야 하므로 인증된 행에만 거는 함수 인덱스를 쓴다 — NULL끼리는 겹쳐도 된다.
-- 이미 두 계정에 인증된 번호가 있으면 이 문장은 실패한다. 어느 계정의 것인지는 사람이 정하고 다시 적용한다.
ALTER TABLE `user`
    ADD UNIQUE INDEX `ux_user_phone_verified`
        ((CASE WHEN `phone_verified_at` IS NULL THEN NULL ELSE `phone_number` END));
