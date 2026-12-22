import { useEffect, useRef, useState, type ReactNode } from 'react'
import { tradeApi, type PaymentStatus } from '../../api'

type State = PaymentStatus['state']

/**
 * 상태마다 제목 한 줄. 본문은 서버의 `nextAction`이다(trade-api `GET /api/payments/{id}`).
 * 예전 결제 화면은 상태와 무관하게 `결제 결과 확인 중`이라, 5xx 뒤 같은 키로 다시 산 요청이 앞 결제의
 * 실패를 돌려줘도(trade-api §1.5) 제목은 확인 중이었다.
 */
const copy: Record<State, { title: string; hint?: string; settled: boolean }> = {
  AWAITING_RESULT: { title: '결제 결과 확인 중', hint: '중복 결제를 시도하지 마세요.', settled: false },
  UNDER_REVIEW: { title: '관리자가 결제를 확인하고 있어요', hint: '확인이 끝나면 알림으로 알려 드려요. 중복 결제를 시도하지 마세요.', settled: false },
  PAID: { title: '결제가 완료됐어요', settled: true },
  FAILED: { title: '결제가 완료되지 않았어요', settled: true },
  OFFSET_BY_REFUND: { title: '결제가 취소되고 환불됐어요', settled: true },
}

/**
 * 다시 묻는 간격. 결과 대기(`AWAITING_RESULT`)는 대사가 몇 분 안에 끝내므로 처음 열 번은 3초,
 * 그 뒤로는 15초다. 관리자 확인은 사람이 하는 일이라 30초다. 끝난 상태는 묻지 않는다.
 */
function pollDelay(state: State, polls: number): number | null {
  if (state === 'AWAITING_RESULT') return polls < 10 ? 3_000 : 15_000
  if (state === 'UNDER_REVIEW') return 30_000
  return null
}

/**
 * 결제 하나의 상태. 끝나지 않은 결제는 스스로 다시 묻고, 주문이 생기면 `onPaid`, 청구 없이 끝나면
 * `onSettled`를 부른다(결제 화면은 거기서 멱등키를 버린다 — 같은 키로는 같은 실패만 재생된다).
 * 조회가 실패하면 보이던 상태를 두고 같은 간격으로 다시 묻는다.
 */
export default function PaymentStatusPanel({ token, status, onPaid, onSettled, action }: {
  token: string
  status: PaymentStatus
  onPaid: (orderId: number) => void
  onSettled?: (status: PaymentStatus) => void
  action?: ReactNode
}) {
  const [source, setSource] = useState(status)
  const [current, setCurrent] = useState(status)
  const [polls, setPolls] = useState(0)
  if (source !== status) { setSource(status); setCurrent(status); setPolls(0) }

  useEffect(() => {
    const delay = pollDelay(current.state, polls)
    if (delay === null) return
    let live = true
    const timer = setTimeout(() => {
      void tradeApi.payment(token, current.id).catch(() => null).then(next => {
        if (!live) return
        if (next) setCurrent(next)
        setPolls(count => count + 1)
      })
    }, delay)
    return () => { live = false; clearTimeout(timer) }
  }, [current, polls, token])

  // 같은 결과로 두 번 부르지 않는다 — 부모가 다시 그려져 콜백이 바뀌어도 한 번이다.
  const reported = useRef('')
  useEffect(() => {
    const mark = `${current.id}:${current.state}:${current.orderId ?? ''}`
    if (reported.current === mark) return
    if (current.state === 'PAID' && current.orderId) { reported.current = mark; onPaid(current.orderId) }
    else if (current.state === 'FAILED' || current.state === 'OFFSET_BY_REFUND') { reported.current = mark; onSettled?.(current) }
  }, [current, onPaid, onSettled])

  const { title, hint, settled } = copy[current.state]
  const failed = settled && current.state !== 'PAID'
  return <section role="status" className={`rounded-md border p-4 ${failed ? 'border-orange-soft bg-orange-soft' : 'border-green-line bg-green-soft'}`}>
    <h2 className="font-bold">{title}</h2>
    <p className="mt-1 text-sm">{current.nextAction}</p>
    {hint && <p className="mt-2 text-xs text-ink-secondary">결제 번호 {current.id} · {hint}</p>}
    {action && <div className="mt-3">{action}</div>}
  </section>
}
