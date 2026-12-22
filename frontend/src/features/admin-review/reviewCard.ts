import type { Command, PaymentReview, PenaltyReview, RefundReview, ReviewItems, ReviewKind, SettlementReview } from './api'

/** 판정 버튼 하나. `consequence`는 되돌릴 수 없는 일이라 확인창에서 미리 말한다. */
export type ReviewAction = { label: string; consequence: string; danger?: string; command: Command }

export type ReviewCard = {
  id: number
  title: string
  amount: number
  /** 무엇이 확인되지 않았는지. */
  situation: string
  warning?: string
  people: string
  since: string | null
  numbers: string
  actions: ReviewAction[]
}

export const kinds: { kind: ReviewKind; label: string; guide: string }[] = [
  { kind: 'payments', label: '결제', guide: '카드 승인이 났는지 끝내 알 수 없던 결제입니다. 토스 콘솔에서 승인 여부를 확인하고 정합니다.' },
  { kind: 'settlements', label: '정산', guide: '판매자에게 보내지 못했거나 보낸 결과를 모르는 정산입니다. 은행 거래 내역을 확인하고 정합니다.' },
  { kind: 'refunds', label: '환불', guide: '카드 취소가 끝나지 않은 환불입니다. 여기 있는 동안 구매자는 돈을 돌려받지 못했을 수 있습니다.' },
  { kind: 'penalties', label: '페널티', guide: '판매자 카드로 청구됐는지 끝내 알 수 없던 페널티입니다. 토스 콘솔에서 청구 여부를 확인하고 정합니다.' },
]

const settlementReasons: Record<SettlementReview['reason'], string> = {
  RESULT_UNKNOWN: '이체를 보냈지만 결과를 모릅니다. 이미 나갔을 수 있습니다.',
  RETRY_EXHAUSTED: '은행이 이체를 계속 거절했습니다. 나간 돈은 없습니다.',
  ACCOUNT_MISSING: '보낼 인증 계좌가 없었습니다. 나간 돈은 없습니다.',
}

const refundCauses: Record<RefundReview['cause'], string> = {
  SELLER_CANCEL: '판매자 취소', DISPUTE_BUYER_WON: '분쟁 환불 승인', APPROVAL_COMPENSATION: '주문 없이 승인된 결제 취소',
}

function payment(item: PaymentReview): ReviewCard {
  const base = { type: 'reconcile' as const, guard: { listingVersion: item.listingVersion }, round: item.unknownSince }
  return {
    id: item.paymentId, title: item.performanceTitle, amount: item.totalAmount,
    situation: `${item.path === 'AUTOMATIC' ? '자동구매' : '직접 구매'} 카드 승인 결과를 모릅니다. 매물은 판매가 멈춰 있습니다.`,
    people: `구매자 ${item.buyerNickname}`, since: item.unknownSince,
    numbers: `결제 번호 ${item.paymentId} · 매물 번호 ${item.listingId}`,
    actions: [
      { label: '승인 안 됨으로 확정', consequence: '결제를 실패로 끝내고 매물을 다시 판매합니다.', danger: '실제로 승인된 결제라면 구매자는 돈만 내고 주문이 없습니다.', command: { ...base, outcome: 'FAILED' } },
      { label: '승인됨으로 확정', consequence: '주문을 만들고 매물을 판매 완료로 바꿉니다. 카드를 새로 결제하지 않습니다.', command: { ...base, outcome: 'SUCCEEDED' } },
    ],
  }
}

function settlement(item: SettlementReview): ReviewCard {
  const base = { type: 'reconcile' as const, guard: { orderVersion: item.orderVersion }, round: item.waitingSince }
  // 서버는 구매확정(CONFIRMED) 주문의 정산만 다시 보낸다(AP-ORDER-008). 분쟁 환불로 끝난 주문은 여기서 끝난다.
  const resends = item.orderStatus === 'CONFIRMED'
  return {
    id: item.settlementId, title: item.performanceTitle, amount: item.amount,
    situation: settlementReasons[item.reason],
    warning: resends ? undefined : '구매확정 상태가 아닌 주문입니다. 환불과 겹치지 않는지 함께 확인해 주세요.',
    people: `판매자 ${item.sellerNickname}`, since: item.waitingSince,
    numbers: `정산 번호 ${item.settlementId} · 주문 번호 ${item.orderId}${item.operationRef === null ? '' : ` · 이체 작업 번호 ${item.operationRef}`}`,
    actions: [
      {
        label: '이체 안 됨으로 확정',
        consequence: resends ? '잠시 뒤 판매자 계좌로 다시 보냅니다.' : '정산을 실패로 끝내고 다시 보내지 않습니다.',
        danger: resends && item.reason === 'RESULT_UNKNOWN' ? '이미 나간 돈이라면 두 번 나갑니다. 은행 거래 내역에 없는 것을 확인했을 때만 확정해 주세요.' : undefined,
        command: { ...base, outcome: 'FAILED' },
      },
      { label: '이체됨으로 확정', consequence: '정산을 끝내고 판매자에게 입금 알림을 보냅니다. 돈을 새로 보내지 않습니다.', command: { ...base, outcome: 'SUCCEEDED' } },
    ],
  }
}

function refund(item: RefundReview): ReviewCard {
  // 승인 보상 환불만 주문이 없고 매물 version으로 판정한다(trade-api.md §1.6).
  const guard = item.orderVersion === null ? { listingVersion: item.listingVersion! } : { orderVersion: item.orderVersion }
  const base = { guard, round: item.waitingSince }
  const failed = item.state === 'FAILED'
  const settled = item.settlementState !== null && item.settlementState !== 'FAILED'
  return {
    id: item.refundId, title: item.performanceTitle, amount: item.amount,
    situation: `${refundCauses[item.cause]} · ${failed ? '카드 취소가 안 된 것으로 확정했습니다. 다시 시도해야 구매자가 돈을 받습니다.' : '카드 취소가 됐는지 확인이 필요합니다.'}`,
    warning: settled ? '이 주문은 판매자 정산을 이미 보냈을 수 있습니다. 환불하면 두 번 내게 되니 회수 방법부터 정해 주세요.' : undefined,
    people: `구매자 ${item.buyerNickname}`, since: item.waitingSince,
    numbers: `환불 번호 ${item.refundId} · ${item.orderId === null ? `매물 번호 ${item.listingId}` : `주문 번호 ${item.orderId}`}`,
    actions: failed
      ? [{ label: '카드 취소 다시 시도', consequence: '카드사에 취소 요청을 새로 보냅니다.', danger: '이미 취소된 결제인지 먼저 확인해 주세요.', command: { ...base, type: 'retry' } }]
      : [
          { label: '취소 안 됨으로 확정', consequence: '구매자는 아직 돈을 받지 못한 상태로 남습니다. 확정한 뒤 이 목록에서 다시 시도할 수 있습니다.', command: { ...base, type: 'reconcile', outcome: 'FAILED' } },
          { label: '취소됨으로 확정', consequence: `${item.orderId === null ? '환불을 끝냅니다.' : '환불을 끝내고 주문을 종결합니다.'} 카드 취소를 새로 보내지 않습니다.`, danger: '실제로 취소되지 않았다면 구매자는 돈을 돌려받지 못합니다.', command: { ...base, type: 'reconcile', outcome: 'SUCCEEDED' } },
        ],
  }
}

function penalty(item: PenaltyReview): ReviewCard {
  const base = { type: 'reconcile' as const, guard: { orderVersion: item.orderVersion }, round: item.waitingSince }
  return {
    id: item.penaltyId, title: item.performanceTitle, amount: item.amount,
    situation: '판매자 카드 청구 결과를 모릅니다. 구매자 환불과는 상관없습니다.',
    people: `판매자 ${item.sellerNickname} · 구매자 ${item.buyerNickname}`, since: item.waitingSince,
    numbers: `페널티 번호 ${item.penaltyId} · 주문 번호 ${item.orderId}`,
    actions: [
      { label: '청구 안 됨으로 확정', consequence: '구매자에게 포인트를 적립하지 않고 끝냅니다. 다시 청구하지 않습니다.', command: { ...base, outcome: 'FAILED' } },
      { label: '청구됨으로 확정', consequence: `구매자 ${item.buyerNickname}에게 ${item.amount.toLocaleString('ko-KR')}P를 적립합니다. 판매자 카드를 새로 청구하지 않습니다.`, command: { ...base, outcome: 'SUCCEEDED' } },
    ],
  }
}

const toCard: { [K in ReviewKind]: (item: ReviewItems[K]) => ReviewCard } = {
  payments: payment, settlements: settlement, refunds: refund, penalties: penalty,
}

export function reviewCards<K extends ReviewKind>(kind: K, items: ReviewItems[K][]): ReviewCard[] {
  return items.map(toCard[kind])
}
