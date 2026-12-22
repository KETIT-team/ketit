import { Link } from 'react-router'
import type { AutomaticPurchase } from '../../api/commerce'
import Button from '../common/Button'
import { buttonClass } from '../common/buttonStyles'
import { dayOnly } from '../common/datetime'
import { cardClass } from '../my/ui'
import { TrashIcon } from '../../AppShell/icons'
import { conditionChips } from './agentConditions'

const LABEL: Record<string, string> = {
  DONE: '구매 완료', PAYMENT_FAILED: '결제 실패', PAYMENT_METHOD_INVALID: '결제수단 오류',
  EXPIRED: '만료됨', CANCELLED: '취소됨',
}

/**
 * 색은 넷이고 각자 한 뜻이다(설계 §3.3). 초록 정상 · 빨강 오류 · 회색 중립.
 * 주황은 진행 중 카드의 임박 표시 전용이라 여기 없다.
 */
const TONE: Record<string, string> = {
  DONE: 'bg-green-soft text-brand-green',
  PAYMENT_FAILED: 'bg-red-50 text-red-800',
  PAYMENT_METHOD_INVALID: 'bg-red-50 text-red-800',
  EXPIRED: 'bg-soft text-ink-secondary',
  CANCELLED: 'bg-soft text-ink-secondary',
}

/** 왜 끝났는지. 상태 배지만으로는 다음에 뭘 해야 하는지 알 수 없다. */
const endedBecause: Partial<Record<AutomaticPurchase['status'], string>> = {
  PAYMENT_FAILED: '결제가 승인되지 않아 이 매물을 놓쳤어요. 카드 상태를 확인한 뒤 다시 등록하세요.',
  PAYMENT_METHOD_INVALID: '연결된 카드를 쓸 수 없어요. 카드를 먼저 등록하거나 교체해야 다시 등록할 수 있어요.',
  EXPIRED: '만료 시각까지 조건에 맞는 매물이 없었어요.',
}
/**
 * PAYMENT_FAILED에는 원인이 둘 뭉쳐 있다 — 카드가 승인되지 않은 경우와, 승인은 됐는데
 * 주문을 만들지 못해 취소·환불된 경우(AP-PAY-008)다. 후자에게 "카드 상태를 확인하세요"는
 * 거짓이고 사용자가 할 수 있는 일도 없다. 결제의 노출 상태가 그 구별자다(trade-api.md §1.13).
 *
 * 두 값을 다 본다. 보상 직후에는 승인이 남아 있어 `PAID`이고, 카드 취소가 끝나야
 * `OFFSET_BY_REFUND`가 된다 — 그 사이 창에서도 카드 탓을 하면 안 된다.
 */
const compensated = new Set(['PAID', 'OFFSET_BY_REFUND'])
const reasonFor = (item: AutomaticPurchase) =>
  item.status === 'PAYMENT_FAILED' && compensated.has(item.payment?.state ?? '')
    ? '결제는 승인됐지만 주문을 만들지 못해 취소했어요. 결제하신 카드로 환불되며, 같은 조건으로 다시 등록할 수 있어요.'
    : endedBecause[item.status]

/**
 * 끝난 자동구매 한 건. 포스터 없이 높이를 절반으로 줄인다 — 훑어보고 다시 등록하거나
 * 주문으로 건너가는 자리다.
 *
 * <p><b>끝난 시각을 적지 않는다.</b> `agent.updated_at`은 DB에 있으나 API 응답에 없다.
 * 등록일로 대신한다 — 만료 예정 시각을 종결 카드에 박는 것보다 정직하다(설계 §3.5).
 */
export default function AgentEndedCard({
  agent, title, eventInfo, busy, recreated, recreateBlocked, onRecreate, onHide,
}: {
  agent: AutomaticPurchase
  title: string
  eventInfo?: string
  busy: boolean
  /** 이 원본으로 이미 재생성한 자동구매가 목록에 있는가(AP-REG-007, 원본당 재생성 한 번). */
  recreated?: boolean
  /** 재등록하면 반드시 거절되는 이유(고른 회차·마지막 회차 시작). 있으면 버튼 대신 이 문장을 적는다. */
  recreateBlocked?: string | null
  onRecreate: () => void
  /** 목록에서 지우기(`AP-REG-011`). 확인은 목록이 모달로 받는다 — 되돌리는 API가 없다. */
  onHide?: () => void
}) {
  const chips = conditionChips(agent).slice(0, 2)
  const reason = reasonFor(agent)
  return (
    <article className={`${cardClass} grid min-w-0 grid-cols-1 gap-2.5`}>
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0"><h3 className="line-clamp-2 text-sm font-bold text-ink [overflow-wrap:anywhere]">{title}</h3>{eventInfo && <p className="mt-1 truncate text-xs text-ink-secondary">{eventInfo}</p>}</div>
        <div className="flex shrink-0 items-start gap-1">
          <span className={`rounded-pill px-2 py-0.5 text-[11px] font-extrabold ${TONE[agent.status] ?? TONE.CANCELLED}`}>
            {LABEL[agent.status] ?? agent.status}
          </span>
          {/* 44px 터치 영역은 두되 카드 머리 높이는 늘리지 않는다 — 음수 여백으로 모서리에 붙인다. */}
          {onHide && <button type="button" aria-label="이 기록 삭제" disabled={busy} onClick={onHide}
            className="-mr-2 -mt-2.5 grid size-11 place-items-center rounded-md text-ink-secondary hover:bg-soft disabled:opacity-50">
            <TrashIcon className="size-[18px]" />
          </button>}
        </div>
      </div>
      <div className="flex flex-wrap gap-1.5">
        {chips.map((chip, index) => (
          <span key={chip} className={`rounded-pill bg-soft px-2 py-0.5 text-[11.5px] tabular-nums ${index === 0 ? 'font-extrabold text-ink' : 'font-bold text-ink-secondary'}`}>
            {chip}
          </span>
        ))}
        <span className="rounded-pill bg-soft px-2 py-0.5 text-[11.5px] font-bold tabular-nums text-ink-secondary">
          {dayOnly(agent.createdAt)}
        </span>
      </div>
      {reason && <p className="rounded-md bg-orange-soft p-3 text-xs leading-5 text-ink">{reason}</p>}
      {/* DONE은 재생성 대상이 아니다(AgentStatus.RECREATABLE에 없다) — 주문이 아직 안 실려
          왔으면 액션을 그리지 않는다. 그리면 누를 때마다 409가 나는 죽은 버튼이 된다.
          PAYMENT_METHOD_INVALID는 다시 등록을 눌러도 409로 반드시 실패한다(카드를 먼저
          고쳐야 한다) — 그래서 재등록 버튼 대신 결제수단 관리로 보낸다. */}
      {agent.status === 'DONE'
        ? agent.orderId !== null && <Link to={`/trade/${agent.orderId}`} className={buttonClass('secondary')}>주문 보기</Link>
        : agent.status === 'PAYMENT_METHOD_INVALID'
          ? <Link to="/my/payments" className={buttonClass('secondary')}>결제수단 관리</Link>
          : recreated
            ? <p className="text-xs font-semibold text-ink-secondary">이미 다시 등록했어요</p>
            : recreateBlocked
              ? <p className="text-xs font-semibold text-ink-secondary">{recreateBlocked}</p>
              : <Button variant="secondary" disabled={busy} onClick={onRecreate}>같은 조건으로 다시 등록</Button>}
    </article>
  )
}
