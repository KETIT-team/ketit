/**
 * 새 비밀번호의 길이 규칙. 가입(`password`)과 재설정(`newPassword`)이 같은 8–72자다
 * (`docs/api/account-api.md`). 한 곳에 두어 두 화면이 서로 다른 때에 막지 않게 한다.
 * 글자 수 상한은 입력칸의 `maxLength`가 지킨다. 서버는 72바이트까지만 받으므로(bcrypt) 한글처럼 한 자가
 * 여러 바이트인 글자는 바이트로 한 번 더 본다.
 */
export const PASSWORD_MIN_LENGTH = 8
export const PASSWORD_MAX_LENGTH = 72

export const PASSWORD_HINT = `${PASSWORD_MIN_LENGTH}자 이상 ${PASSWORD_MAX_LENGTH}자 이하로 입력해주세요.`

/** 새로 정하는 비밀번호의 오류 문구. 통과하면 빈 문자열이다. 로그인에는 쓰지 않는다. */
export function newPasswordError(password: string): string {
  if (password === '') return '비밀번호를 입력해주세요.'
  if (password.length < PASSWORD_MIN_LENGTH) return `비밀번호는 ${PASSWORD_MIN_LENGTH}자 이상이어야 합니다.`
  if (new TextEncoder().encode(password).length > PASSWORD_MAX_LENGTH) return '비밀번호가 너무 깁니다. 한글은 24자까지 쓸 수 있습니다.'
  return ''
}
