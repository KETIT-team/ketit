/** 층 표기. 지하는 음수로 저장하지만(LIST-REG-008) 티켓에는 `지하 1층`으로 적힌다. 정수가 아니면 빈 문자열. */
export function floorLabel(value: number | string): string {
  if (!/^-?\d+$/.test(String(value).trim())) return ''
  const floor = Number(value)
  return floor < 0 ? `지하 ${-floor}층` : `${floor}층`
}
