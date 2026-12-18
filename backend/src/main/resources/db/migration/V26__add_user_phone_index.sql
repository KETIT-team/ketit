-- 인증된 번호의 유일성 검사(ACC-PHONE-001·ACC-PHONE-003)가 가입·번호 변경·비밀번호 재설정마다
-- user를 phone_number로 찾는데, 이 컬럼에 인덱스가 없어 회원 표 전체를 훑었다.
-- 유일 인덱스로 만들지 않는다 — 미인증 번호는 여러 계정에 같을 수 있고(가입 시 인증을 요구하지 않는다,
-- ACC-AUTH-001), 유일성은 phone_verified_at이 non-null인 행에만 걸리는 애플리케이션 규칙이다.
ALTER TABLE `user` ADD INDEX `ix_user_phone` (`phone_number`);
