import { useCallback, useEffect, useState } from 'react'
import { Link, Navigate, useSearchParams } from 'react-router'
import { useBackBarTitle } from '../../AppShell/backBarTitle'
import { ApiError, tradeApi, type BuyerOrderItem } from '../../api'
import { useAuth } from '../../auth/AuthProvider'
import { USE_MOCK_API } from '../../config/runtime'
import { ErrorState, LoadingState } from '../../features/common/AsyncState'
import { loadAllOrders } from '../../features/my/allOrders'
import { isClosedOrder } from '../../features/my/derive'
import { DealCard, EmptyNote, TabBar } from '../../features/my/ui'
import { orderStatusLabel } from '../../data/mockData'
import { useStore } from '../../data/store'
import { sessionAt } from '../../features/common/datetime'
import OffersPage from '../OffersPage'

/** 구매 내역과 가격제안. 자동구매는 /agents에서 관리한다. */
const tabs = [['upcoming', '진행 중'], ['past', '지난 거래'], ['offers', '가격제안']] as const
type Tab = (typeof tabs)[number][0]

/** 탭은 URL이 정본이다 — 옛 `/my/offers` 링크가 `?tab=offers`로 들어온다. */
function useTab(): [Tab, (next: Tab) => void] {
  const [params, setParams] = useSearchParams()
  const requested = params.get('tab')
  const tab: Tab = requested === 'offers' ? 'offers' : requested === 'past' ? 'past' : 'upcoming'
  return [tab, (next) => setParams(next === 'upcoming' ? {} : { tab: next }, { replace: true })]
}

/**
 * 원본 `purchase-history` 5691. 두 번째 줄(`자동구매 감시 중`)은 주문이 아니라
 * ACTIVE 예약구매다 — `orders` + ACTIVE `agents`에서 파생하고 별도 원본을 만들지 않는다.
 * 상태 어휘는 고정이고, 화면에는 `orderStatusLabel` 매핑만 그린다 — 원시 enum은 내보내지 않는다.
 */
function MockPurchaseHistoryPage() {
  const { orders, tickets } = useStore()
  // 탭은 URL이 정본이다 — 옛 `/my/offers` 링크가 `?tab=offers`로 들어온다.
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') ?? 'all'
  const setTab = (next: string) => setParams(next === 'all' ? {} : { tab: next }, { replace: true })
  const upcoming = orders.filter((o) => !isClosedOrder(o.status))
  const past = orders.filter((o) => isClosedOrder(o.status))
  const total = orders.length
  useBackBarTitle(`구매 관리 (${total})`)

  const showOrders = tab === 'all' ? orders : tab === 'upcoming' ? upcoming : tab === 'past' ? past : []

  return (
    <div>
      <h1 className="sr-only">구매 관리</h1>
      <Link className="mb-3 inline-flex min-h-11 items-center font-bold text-brand-green" to="/my/reviews/write">확정 주문 · 거래 리뷰</Link>
      <TabBar
        active={tab}
        onSelect={setTab}
        tabs={[
          { id: 'all', label: '전체', count: total },
          { id: 'upcoming', label: '진행 중', count: upcoming.length },
          { id: 'past', label: '지난 거래', count: past.length },
          { id: 'offers', label: '가격제안' },
        ]}
      />
      {/* 가격제안·자동구매 탭에서는 주문 목록을 아예 그리지 않는다. `&&`로 얹어만 두면 주문이
          0건이라 "아직 자동구매가 없습니다" 밑에 "이 조건의 구매 내역이 없어요"가 같이 떠
          빈 상태가 둘이 된다(실측). 아래 실제 API 경로는 이미 삼항으로 갈라 놓았다. */}
      {tab === 'offers' ? <OffersPage /> : <>
      <div className="grid gap-4 md:grid-cols-2">
        {showOrders.length === 0 && (
          <EmptyNote action={{ label: '매물 둘러보기', to: '/' }}>이 조건의 구매 내역이 없어요</EmptyNote>
        )}
        {showOrders.map((order) => {
          const ticket = tickets.find((t) => t.id === order.ticketId)
          if (!ticket) return null
          return (
            <DealCard
              key={order.id}
              poster={ticket.poster}
              title={ticket.title}
              badge="KETIT 페이 보관"
              price={order.amount + order.deliveryFee}
              // 실제 API 카드(ApiOrderCard)와 같이 공연 일시·공연장을 적는다. 결제 시각만 적으면
              // "구매한 공연 날짜가 안 나온다"로 읽힌다(목업 빌드에서 받은 피드백).
              sub={`${ticket.dateLabel} · ${ticket.venue}`}
              to={`/trade/${order.id}`}
              aside={
                <span className="text-xs font-bold text-brand-green">{orderStatusLabel[order.status]}</span>
              }
            />
          )
        })}
      </div>
      </>}
    </div>
  )
}

export function ApiOrderCard({ order }: { order: BuyerOrderItem }) {
  const startsAt = sessionAt(order.listing.sessionStartsAt)
  return <article className="grid gap-2 rounded-md bg-surface p-4 shadow-sm">
    <div className="flex items-start justify-between gap-3">
      <div className="min-w-0"><h2 className="truncate font-bold">{order.listing.performanceTitle}</h2><p className="mt-1 text-xs text-ink-secondary">{startsAt}{order.listing.venueName ? ` · ${order.listing.venueName}` : ''}</p></div>
      <span className="shrink-0 rounded-pill bg-green-soft px-2 py-1 text-xs font-bold text-brand-green">{orderStatusLabel[order.status]}</span>
    </div>
    <div className="flex items-end justify-between gap-3"><p className="text-xs text-ink-secondary">{order.listing.seatGrade} · {order.quantity}매</p><strong className="text-lg">{order.totalAmount.toLocaleString('ko-KR')}원</strong></div>
    <div className={`mt-1 grid gap-2 ${order.status === 'CONFIRMED' ? 'grid-cols-2' : ''}`}>
      <Link className="inline-flex min-h-11 items-center justify-center rounded-md border border-line text-sm font-bold" to={`/trade/${order.id}`}>거래 상세</Link>
      {order.status === 'CONFIRMED' && <Link className="inline-flex min-h-11 items-center justify-center rounded-md bg-ink text-sm font-bold text-surface" to={`/trade/${order.id}/review`}>리뷰 작성</Link>}
    </div>
  </article>
}

function ApiPurchaseHistoryPage() {
  const { token } = useAuth()
  const [tab, setTab] = useTab()
  const [orders, setOrders] = useState<BuyerOrderItem[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<unknown>(null)
  const [retry, setRetry] = useState(0)
  useBackBarTitle('구매 관리')

  useEffect(() => {
    let active = true
    queueMicrotask(() => {
      if (!active) return
      setLoading(true); setError(null)
      if (!token) { setError(new ApiError(401, 'UNAUTHENTICATED', '로그인이 필요합니다.')); setLoading(false); return }
      loadAllOrders((cursor) => tradeApi.orders(token, { limit: 100, cursor })).then((items) => { if (active) setOrders(items) }).catch((cause) => { if (active) setError(cause) }).finally(() => { if (active) setLoading(false) })
    })
    return () => { active = false }
  }, [token, retry])

  const shown = orders.filter((order) => isClosedOrder(order.status) === (tab === 'past'))
  const reload = useCallback(() => setRetry((value) => value + 1), [])
  return <div>
    <h1 className="sr-only">구매 관리</h1>
    <Link className="mb-3 inline-flex min-h-11 items-center font-bold text-brand-green" to="/my/reviews/write">확정 주문 · 거래 리뷰</Link>
    <div className="mb-3 flex border-b border-line">
      {tabs.map(([id, label]) => <button key={id} type="button" aria-pressed={tab === id} onClick={() => setTab(id)} className={`min-h-11 flex-1 border-b-2 text-sm font-semibold ${tab === id ? 'border-green-deep text-brand-green' : 'border-transparent text-ink-secondary'}`}>{label}</button>)}
    </div>
    {tab === 'offers' ? <OffersPage /> : <>
      {loading && <LoadingState />}
      {!!error && <ErrorState error={error} action={<button className="min-h-11 rounded-md border border-line px-4 font-bold" onClick={reload}>다시 시도</button>} />}
      {!loading && !error && <div className="grid gap-3">{shown.length === 0 ? <EmptyNote action={{ label: '매물 둘러보기', to: '/' }}>이 조건의 구매 내역이 없어요</EmptyNote> : shown.map((order) => <ApiOrderCard key={order.id} order={order} />)}</div>}
    </>}
  </div>
}

export default function PurchaseHistoryPage() {
  const [params] = useSearchParams()
  if (params.get('tab') === 'agents') {
    return <Navigate to={params.get('sub') === 'ended' ? '/agents?sub=ended' : '/agents'} replace />
  }
  return USE_MOCK_API ? <MockPurchaseHistoryPage /> : <ApiPurchaseHistoryPage />
}
