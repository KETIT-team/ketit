import type { AutomaticPurchase } from '../../api/commerce'

/**
 * 등록·재등록 뒤에 보여 줄 화면과 안내. 응답의 `status`는 즉시 탐색까지 끝난 값이라
 * (trade-api.md `POST /api/automatic-purchases`) 이미 결제됐거나 실패했을 수 있다.
 */
export function afterRegistration(
  agent: Pick<AutomaticPurchase, 'status' | 'orderId'>, waitingNotice: string,
): { to: string; notice: string } {
  if (agent.orderId !== null) {
    return { to: `/trade/${agent.orderId}`, notice: '조건에 맞는 티켓이 있어 바로 결제했어요.' }
  }
  if (agent.status === 'PAYMENT_FAILED') {
    return { to: '/agents?sub=ended', notice: '조건에 맞는 티켓을 찾았지만 구매하지 못했어요. 아래에서 이유를 확인해 주세요.' }
  }
  if (agent.status === 'PAYMENT_PENDING') {
    return { to: '/agents', notice: '조건에 맞는 티켓을 찾아 결제 결과를 확인하고 있어요.' }
  }
  return { to: '/agents', notice: waitingNotice }
}
