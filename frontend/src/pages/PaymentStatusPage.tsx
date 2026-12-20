import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { tradeApi, type PaymentStatus } from '../api'
import { useAuth } from '../auth/AuthProvider'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import Button from '../features/common/Button'
import PaymentStatusPanel from '../features/trade/PaymentStatusPanel'

/**
 * 결제 하나의 상태 화면(`/payments/:paymentId`). 결제 확인 중 알림(`PURCHASE_REVIEW_REQUIRED`)이 연다.
 * 그 알림은 예전에 매물 화면으로 갔는데, 거기서는 "결제 진행 중 상태라 구매할 수 없어요"라 정작 그 결제를 한
 * 사람에게 아무것도 말하지 않았다. 주문이 생기면 주문으로 옮기고, 청구 없이 끝나면 그 매물로 가는 길을 둔다.
 */
export default function PaymentStatusPage() {
  const { paymentId } = useParams()
  const { token } = useAuth()
  const navigate = useNavigate()
  const id = paymentId && /^\d+$/.test(paymentId) ? Number(paymentId) : null
  const key = token && id !== null ? `${token}:${id}` : null
  const [loaded, setLoaded] = useState<{ key: string; status: PaymentStatus | null; error: unknown } | null>(null)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    if (!key || !token || id === null) return
    let live = true
    tradeApi.payment(token, id)
      .then(status => { if (live) setLoaded({ key, status, error: null }) })
      .catch(error => { if (live) setLoaded({ key, status: null, error }) })
    return () => { live = false }
  }, [key, token, id, attempt])

  const current = loaded && loaded.key === key ? loaded : null
  if (id === null) return <ErrorState error={new Error('결제 번호가 올바르지 않아요.')} title="결제를 불러오지 못했어요." />
  if (!current) return <LoadingState message="결제 상태를 확인하는 중이에요." />
  if (!current.status) return <ErrorState error={current.error} title="결제를 불러오지 못했어요." action={<Button variant="secondary" onClick={() => setAttempt(count => count + 1)}>다시 불러오기</Button>} />

  const listingId = current.status.listingId
  return <div className="flex w-full flex-col gap-4">
    <h1 className="sr-only">결제 확인</h1>
    <PaymentStatusPanel token={token!} status={current.status} onPaid={orderId => navigate(`/trade/${orderId}`, { replace: true })} />
    {listingId && <Link to={`/tickets/${listingId}`} className="flex min-h-11 items-center justify-center text-sm font-bold text-ink underline underline-offset-4">매물 보기</Link>}
  </div>
}
