import { useEffect, useRef, useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router'
import { ApiError, type ListingStatus, type OwnedListing, type OwnedListingPage, type SellerOrderItem } from '../api'
import { useAuth } from '../auth/AuthProvider'
import { won } from '../data/mockData'
import Button from '../features/common/Button'
import Modal from '../features/common/Modal'
import Toast from '../features/common/Toast'
import PosterImage from '../features/common/PosterImage'
import { buttonClass } from '../features/common/buttonStyles'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import { EmptyNote, TabBar } from '../features/my/ui'
import { sessionAt } from '../features/common/datetime'
import { countdown, presentation } from '../features/home-dutch/model'
import { listingWorkspace } from '../features/sell/workspace'
import { useMyProfile } from '../features/profile/useProfileResource'

const states: Record<ListingStatus, string> = { AVAILABLE: '판매 가능', RESERVED: '예약 중', PAYMENT_PENDING: '결제 중', SOLD: '판매 완료', SUSPENDED_BY_POLICY: '판매 정지' }
/**
 * 정산 상태. 값 목록의 정본은 `docs/requirements/automatic-purchase-requirements.md` §3
 * (`settlement = REQUESTED, UNKNOWN, SUCCEEDED, FAILED, REVIEW_REQUIRED`)이다.
 * 여기서 옮기는 것은 **화면에 보이는 말뿐**이고 값 자체는 손대지 않는다 — 판매자가
 * 가장 먼저 찾는 "내 돈이 어디까지 왔나"가 영어 enum으로 나와 있었다.
 */
const settlementLabels: Record<string, string> = {
  REQUESTED: '요청됨', UNKNOWN: '확인 중', SUCCEEDED: '완료', FAILED: '실패', REVIEW_REQUIRED: '점검 중',
}
/**
 * 자동인하 매물의 살아 있는 줄 — `다음 142,000원 · 00:02:41`.
 *
 * <p>홈 자동인하 구획(`home-dutch`)과 같은 함수·같은 문장·같은 색을 쓴다. 두 화면이 같은 것을
 * 다르게 말하면 판매자가 자기 매물을 두 번 해석해야 한다.
 *
 * <p>값이 아직 없는 상태(`가격 확인 중`)도 같은 자리에 같은 크기로 적는다 — 상태마다 줄이
 * 생겼다 없어지면 1초마다 카드 높이가 흔들린다(홈에서 겪은 것과 같은 이유).
 */
function dropLine(dutch: NonNullable<OwnedListing['dutch']>, serverNow: number) {
  const state = presentation(dutch, serverNow)
  if (state.remaining === null || dutch.nextUnitPrice == null) return state.label
  return `다음 ${won(dutch.nextUnitPrice)} · ${countdown(state.remaining)}`
}

type Action = 'hide' | 'remove' | 'reactivate'
const actionLabels = { hide: '숨기기', remove: '삭제', reactivate: '다시 판매하기' }
const canRequestReactivation = (item: OwnedListing) => !!item.deletedAt || item.status === 'SUSPENDED_BY_POLICY'

/**
 * 판매자가 보는 화면은 이 하나다. 예전에는 `/my/sales`(탭으로 거르는 목록)와
 * `/my/listings`(드롭다운으로 거르는 목록)가 따로 있었고, 같은 `listingApi.mine()`을
 * 읽으면서 한쪽에만 수정·삭제가, 다른 쪽에만 판매 내역이 있었다. 매물을 고치려면
 * 두 화면을 오가야 했고 `/my/sales`의 카드에는 `/my/listings`로 보내는 버튼까지 있었다.
 *
 * 보는 축이 다르므로 탭으로 가른다. `판매 중`·`숨긴 매물`은 매물이고 `판매 내역`은
 * 주문이라 출처가 다르다.
 */
/**
 * **탭 하나가 상태를 가른다.** 예전에는 탭(3개)과 `매물 상태` 셀렉트(6개)가 같은 축을 두 번
 * 쪼갰다 — 조합 18가지 중 뜻이 있는 것은 셋뿐이었고, `판매 중` 탭이 상태를 거르지 않아
 * **팔린 매물이 `판매 중`에 섞여 있었다**(개발 서버 8건). 셀렉트의 `판매 완료`와 탭의
 * `판매 내역`이 각각 매물과 주문을 가리켜 같은 말이 두 뜻이기도 했다.
 *
 * <p>판매자에게 "팔린 매물"과 "그 주문"은 한 가지이므로 `판매 내역`으로 합쳤다.
 */
const views = ['selling', 'sold', 'hidden'] as const
/** `판매 중` = 팔린 것 빼고 전부. 상태 어휘를 늘리지 않고 표현하려면 열거해야 한다. */
const sellingStatuses = ['AVAILABLE', 'RESERVED', 'PAYMENT_PENDING', 'SUSPENDED_BY_POLICY'] as const
type View = (typeof views)[number]
export default function MyListingsPage() {
  const { token } = useAuth()
  const profile = useMyProfile()
  const sellerStatus = profile.data?.sellerStatus
  const suspensionMessage = sellerStatus === 'TEMPORARILY_SUSPENDED' ? '판매 정지가 해제되면 다시 판매할 수 있습니다.'
    : sellerStatus === 'PERMANENTLY_SUSPENDED' ? '판매가 영구 정지되어 다시 판매할 수 없습니다.' : null
  const [params, setParams] = useSearchParams()
  const location = useLocation()
  const requestedView = params.get('view')
  const view: View = views.includes(requestedView as View) ? requestedView as View : 'selling'
  const deleted = view === 'hidden'
  // 숨긴 매물은 상태를 가리지 않는다 — 숨김 자체가 축이다.
  const status = deleted ? undefined : sellingStatuses
  // 판매 내역은 주문이라 매물 목록과 커서·오류·재시도를 따로 가진다. 예전에는 오류 하나를
  // 같이 써서 판매 내역 조회가 실패해도 `다시 불러오기`가 매물 목록의 더 보기를 불렀고,
  // 첫 20건 뒤를 볼 방법도 없었다.
  const [sold, setSold] = useState<{ items: SellerOrderItem[]; nextCursor: string | null } | null>(null)
  const [soldError, setSoldError] = useState<unknown>(null)
  const [soldMore, setSoldMore] = useState(false)
  const [soldRetry, setSoldRetry] = useState(0)
  const soldRequest = useRef(0)
  // 매물별 받은 제안 건수. 실패해도 목록은 그대로 그린다 — 건수는 부가 정보다.
  const [offerCounts, setOfferCounts] = useState<Record<number, number>>({})
  const [page, setPage] = useState<OwnedListingPage | null>(null)
  const [error, setError] = useState<{ cause: unknown; page: 'first' | 'next' } | null>(null)
  const [loading, setLoading] = useState(true)
  const [more, setMore] = useState(false)
  const [retry, setRetry] = useState(0)
  const [confirmation, setConfirmation] = useState<{ item: OwnedListing; action: Action } | null>(null)
  const [actionError, setActionError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState<string>(location.state?.notice ?? '')
  const request = useRef(0)
  const mutating = useRef(false)
  // 카운트다운 기준은 서버 시각이다(`pricedAt`). 기기 시계가 틀어져 있어도 남은 시간이 맞는다.
  const [serverNow, setServerNow] = useState(Number.NaN)
  const clockOffset = useRef(0)
  const listingScope = useRef<{ token: string | null; deleted: boolean } | null>(null)
  const refreshedFor = useRef('')
  useEffect(() => {
    const generation = ++request.current
    const changedScope = listingScope.current?.token !== token || listingScope.current?.deleted !== deleted
    listingScope.current = { token, deleted }
    // 계정·필터가 바뀔 때만 목록을 비운다. 같은 목록의 자동 갱신과 작업 후 재조회는 화면을 유지한다.
    // eslint-disable-next-line react/set-state-in-effect
    if (changedScope) { setLoading(true); setPage(null) }
    // eslint-disable-next-line react/set-state-in-effect
    setError(null); setMore(false)
    if (!token) { setError({ cause: new Error('로그인이 필요합니다.'), page: 'first' }); setLoading(false); return }
    listingWorkspace.mine(token, { status, deleted, limit: 20 }).then((result) => {
      if (generation === request.current) setPage(result)
    }).catch((cause) => { if (generation === request.current) setError({ cause, page: 'first' }) }).finally(() => { if (generation === request.current) setLoading(false) })
    const invalidate = () => { request.current++ }; return invalidate
  }, [token, status, deleted, retry])

  useEffect(() => {
    if (!page) return
    clockOffset.current = Date.parse(page.pricedAt) - Date.now()
    // Sync the countdown clock to the page the server just priced.
    // eslint-disable-next-line react/set-state-in-effect
    setServerNow(Date.now() + clockOffset.current)
  }, [page])

  // 인하 시각이 지나면 값이 멈춘 채로 남는다. 그 순간에만 조용히 다시 읽어 현재가를 따라 내린다.
  useEffect(() => {
    const dutchItems = page?.items.filter((item) => item.dutch) ?? []
    if (!dutchItems.length) return
    const timer = window.setInterval(() => {
      const now = Date.now() + clockOffset.current
      setServerNow(now)
      const due = dutchItems.filter((item) => presentation(item.dutch!, now).due)
      const key = due.map((item) => `${item.listingId}:${item.dutch!.nextDropAt}`).join(',')
      // 같은 하락에 대해 한 번만 재조회한다. 응답이 오기 전까지 계속 `due`이므로 키로 막는다.
      if (key && key !== refreshedFor.current) { refreshedFor.current = key; setRetry((value) => value + 1) }
    }, 1000)
    return () => window.clearInterval(timer)
  }, [page])

  // 매물 목록과 따로 읽는다. 이쪽이 실패해도 매물이 안 보이면 안 되고, 반대도 마찬가지다.
  useEffect(() => {
    if (!token) return
    let active = true
    listingWorkspace.pendingOfferCounts(token)
      .then((counts) => { if (active) setOfferCounts(counts) })
      .catch(() => { if (active) setOfferCounts({}) })
    return () => { active = false }
  }, [token, retry])
  // `retry`가 아니라 `soldRetry`에 반응한다. `retry`는 자동인하 갱신이 1초 단위로 올리므로
  // 거기 묶으면 더 보기로 받아 둔 판매 내역이 인하 시각마다 첫 페이지로 되돌아간다.
  useEffect(() => {
    if (view !== 'sold') return
    const generation = ++soldRequest.current
    // eslint-disable-next-line react/set-state-in-effect
    setSoldError(null); setSoldMore(false)
    if (!token) { setSoldError(new Error('로그인이 필요합니다.')); return }
    listingWorkspace.soldOrders(token, { limit: 20 })
      .then((result) => { if (generation === soldRequest.current) setSold({ items: result.items, nextCursor: result.hasNext ? result.nextCursor : null }) })
      .catch((cause) => { if (generation === soldRequest.current) setSoldError(cause) })
    const invalidate = () => { soldRequest.current++ }; return invalidate
  }, [view, token, soldRetry])
  const loadMoreSold = async () => {
    if (!token || !sold?.nextCursor || soldMore) return
    const generation = soldRequest.current
    setSoldMore(true); setSoldError(null)
    try {
      const result = await listingWorkspace.soldOrders(token, { limit: 20, cursor: sold.nextCursor })
      if (generation === soldRequest.current) setSold((current) => current && { items: [...current.items, ...result.items.filter((item) => !current.items.some((old) => old.id === item.id))], nextCursor: result.hasNext ? result.nextCursor : null })
    } catch (cause) { if (generation === soldRequest.current) setSoldError(cause) }
    finally { if (generation === soldRequest.current) setSoldMore(false) }
  }
  const loadMore = async () => {
    if (!token || !page?.nextCursor || more) return
    const generation = request.current
    setMore(true); setError(null)
    try {
      const result = await listingWorkspace.mine(token, { status, deleted, limit: 20, cursor: page.nextCursor })
      if (generation === request.current) setPage((current) => current && ({ ...result, items: [...current.items, ...result.items.filter((item) => !current.items.some((old) => old.listingId === item.listingId))] }))
    } catch (cause) { if (generation === request.current) setError({ cause, page: 'next' }) }
    finally { if (generation === request.current) setMore(false) }
  }
  const changeView = (next: string) => setParams(next === 'selling' ? {} : { view: next })
  const act = async () => {
    if (!confirmation || !token || mutating.current) return
    if (confirmation.action === 'reactivate' && sellerStatus !== 'ACTIVE') return
    mutating.current = true; setBusy(true); setActionError(null)
    try {
      await listingWorkspace[confirmation.action](token, confirmation.item.listingId, confirmation.item.version)
      setNotice(`${actionLabels[confirmation.action]} 요청이 완료되었습니다. 최신 상태를 확인해주세요.`)
      setConfirmation(null); setRetry((value) => value + 1)
    } catch (cause) {
      setActionError(cause)
      if (cause instanceof ApiError && cause.code === 'SELLER_SUSPENDED') void profile.reload()
    }
    finally { mutating.current = false; setBusy(false) }
  }
  return <div className="grid gap-5">
    <h1 className="sr-only">판매 관리</h1>
    <Toast message={notice} onDone={() => setNotice('')} />
    <TabBar
      active={view}
      onSelect={changeView}
      tabs={[{ id: 'selling', label: '판매 중' }, { id: 'sold', label: '판매 내역' }, { id: 'hidden', label: '숨긴 매물' }]}
    />
    {view === 'sold' && <>
      {sold === null && !soldError && <LoadingState />}
      {!!soldError && <ErrorState error={soldError} action={<Button onClick={() => sold ? void loadMoreSold() : setSoldRetry((value) => value + 1)}>다시 불러오기</Button>} />}
      {sold?.items.length === 0 && <EmptyNote action={{ label: '판매 등록하기', to: '/sell' }}>아직 판매된 매물이 없습니다.</EmptyNote>}
      {!!sold?.items.length && <ul className="grid gap-4">{sold.items.map((order) => <li key={order.id} className="grid gap-2 rounded-lg border border-line bg-surface p-4 sm:p-6">
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0"><h2 className="line-clamp-2 text-base font-bold [overflow-wrap:anywhere]">{order.listing.performanceTitle}</h2><p className="mt-1 text-xs text-ink-secondary">{sessionAt(order.listing.sessionStartsAt)} · {order.listing.seatGrade} · {order.quantity}매</p></div>
          <span className="shrink-0 rounded-pill bg-green-soft px-2 py-1 text-xs font-bold text-brand-green">{order.status === 'CONFIRMED' ? '거래 완료' : '판매 완료'}</span>
        </div>
        <div className="flex items-end justify-between"><span className="text-xs text-ink-secondary">정산 {order.settlementState ? settlementLabels[order.settlementState] ?? order.settlementState : '대기'}</span><strong className="text-lg font-bold">{won(order.totalAmount)}</strong></div>
        <Link className={buttonClass('secondary')} to={`/trade/${order.id}`}>거래 상세</Link>
      </li>)}</ul>}
      {sold?.nextCursor && <Button variant="secondary" busy={soldMore} onClick={() => void loadMoreSold()}>판매 내역 더 보기</Button>}
    </>}
    {view !== 'sold' && loading && <LoadingState />}
    {view !== 'sold' && error && <ErrorState error={error.cause} action={<Button onClick={() => error.page === 'next' ? void loadMore() : setRetry((value) => value + 1)}>다시 불러오기</Button>} />}
    {view !== 'sold' && !!profile.error && page?.items.some(canRequestReactivation) && <ErrorState error={profile.error} title="판매 상태를 확인할 수 없습니다." action={<Button onClick={() => void profile.reload()}>판매 상태 다시 불러오기</Button>} />}
    {view !== 'sold' && !loading && page?.items.length === 0 && <EmptyNote action={{ label: '판매 등록하기', to: '/sell' }}>{view === 'hidden' ? '숨긴 매물이 없습니다.' : '판매 중인 매물이 없습니다.'}</EmptyNote>}
    {view !== 'sold' && page && <ul className="grid gap-4">{page.items.map((item) => {
      const sessionStarted = Date.parse(item.sessionStartsAt) <= Date.parse(page.pricedAt)
      const reactivation = canRequestReactivation(item)
      const reactivationMessage = sessionStarted ? '공연이 시작되어 다시 판매할 수 없습니다.' : suspensionMessage
      return <li key={item.listingId} className="grid gap-4 rounded-lg border border-line bg-surface p-4 sm:p-6">
      {/* 포스터를 붙인다. 마켓·검색·홈 카드에는 다 있는데 여기만 글자뿐이라, 정작 자기
          매물을 관리하는 화면에서 공연을 눈으로 고를 수 없었다. 공용 `PosterImage`가
          없을 때의 대체 표시까지 맡는다.

          **뱃지는 그 카드가 남과 다를 때만 단다.** 예전에는 모든 카드에 `판매 가능`이
          초록으로 붙어 있었다 — 여섯 장이 전부 같으면 구분에 기여하지 못하면서 초록이라는
          신호만 닳는다. 지금 무슨 상태를 보는지는 탭이 말하므로 카드가 다시 적지 않고,
          `일반 판매`도 기본값이라 적지 않는다 — 뱃지가 있으면 자동인하, 없으면 일반이다.

          카드 본문은 매물 상세로 간다 — 판매자가 자기 매물이 구매자에게 어떻게 보이는지
          확인할 길이 없었다. 숨긴 매물은 상세가 404이므로(LIST-STATE-006) 링크를 걸지 않는다.
          버튼은 링크 밖에 둔다. */}
      {(() => {
        const body = <div className="flex min-w-0 items-start gap-3">
          {/* 뱃지는 포스터 위에 겹친다. 글 흐름에 한 줄로 두면 자동인하 매물만 카드가 27px
              높아져 목록의 세로 리듬이 카드마다 달라졌다(실측 201 대 228). 홈 인기 순위의
              `D-n` 뱃지가 같은 자리를 쓴다(`PopularHero`). */}
          <div className="relative shrink-0">
            <PosterImage src={item.posterUrl} alt="" fallbackLabel={item.performanceTitle}
              width={120} height={160} className="aspect-[3/4] w-20 rounded-md bg-soft object-cover" />
            {item.deletedAt ? <span className="absolute left-1 top-1 rounded-sm bg-orange px-1.5 py-0.5 text-[11px] font-extrabold text-white shadow-sm">숨김</span>
              : item.status !== 'AVAILABLE' ? <span className="absolute left-1 top-1 rounded-sm bg-ink px-1.5 py-0.5 text-[11px] font-extrabold text-white shadow-sm">{states[item.status]}</span>
                : item.type === 'DUTCH' && <span className="absolute left-1 top-1 rounded-sm bg-ink px-1.5 py-0.5 text-[11px] font-extrabold text-white shadow-sm">자동인하</span>}
          </div>
          <div className="min-w-0 flex-1">
            {/* 두 줄 자리를 늘 비워 둔다. 공연명 길이는 정보가 아닌데, 그것 때문에 카드
                높이가 달라지면 목록을 훑는 눈이 줄마다 다시 자리를 잡아야 한다. */}
            <h2 className="line-clamp-2 min-h-[2.75rem] break-words text-base font-bold leading-[1.375] [overflow-wrap:anywhere]">{item.performanceTitle}</h2>
            {/* 회차와 좌석을 한 줄에 `·`로 잇지 않는다. 포스터가 폭을 80px 가져가서 360px에서는
                이 줄이 접히는데, 어디서 접힐지가 공연명 길이에 따라 달라져 `2매`만 다음 줄에
                남곤 했다. 줄을 처음부터 둘로 나누면 어느 폭에서든 같은 모양이다. */}
            <p className="mt-0.5 text-sm text-ink-secondary">{sessionAt(item.sessionStartsAt)}</p>
            <p className="text-sm text-ink-secondary">{item.seatGrade} · {item.quantity}매</p>
            <p className="mt-1.5 text-lg font-bold tabular-nums">{won(item.currentUnitPrice)} <span className="text-xs font-normal text-ink-secondary">/ 1매</span></p>
            {/* 살아 움직이는 줄. 홈 자동인하 구획과 같은 함수·문장·색이다(`home-dutch/model`).
                자동인하 카드에만 있으므로 초록이 여기서는 신호로 남는다.

                **최저가는 한 줄 더 쓴다.** 세 값을 한 줄에 이으면 360px에서 228px이 되어
                내용칸 187px을 넘고, `최저`와 금액이 서로 다른 줄로 쪼개진다(실측). 따로 두면
                139px·80px로 둘 다 들어간다. 큰 글씨의 가격 줄에 붙이는 것도 같은 이유로 안 된다. */}
            {item.dutch && <p className="mt-1 text-[11.5px] font-semibold leading-tight text-green-deep tabular-nums">{dropLine(item.dutch, serverNow)}</p>}
            {item.dutch?.nextDropAt != null && <p className="text-[11.5px] leading-tight text-muted tabular-nums">최저 {won(item.dutch.floorPrice)}</p>}
            {/* 예약은 시한부다. `예약 중`만 보이면 판매자는 언제 풀리는지 알 수 없다. */}
            {item.status === 'RESERVED' && item.reservedUntil && <p className="mt-1 text-xs text-ink-secondary">{sessionAt(item.reservedUntil)}까지 예약돼 있어요</p>}
          </div>
        </div>
        return item.deletedAt ? <div>{body}</div>
          : <Link to={`/tickets/${item.listingId}`} className="-m-2 block rounded-md p-2 active:bg-soft">{body}</Link>
      })()}
      {/* 받은 제안은 수정·숨기기·삭제와 나란히 둘 수 없다. 그건 이 매물에 무슨 일이
          일어났다는 <b>알림</b>이지 매물을 손보는 동작이 아니고, 무엇보다 있을 때만 생기는
          버튼을 같은 줄에 끼우면 그 줄이 네 칸이 되면서 삭제가 다음 줄로 밀린다 —
          제안이 온 매물만 삭제 위치가 달라진다. 한 줄 위로 올려 자리를 고정한다. */}
      {!item.deletedAt && !!offerCounts[item.listingId] && <Link className="flex min-h-11 items-center justify-between gap-2 rounded-md border border-green-line bg-green-soft px-4 text-sm font-bold text-brand-green" to={`/tickets/${item.listingId}/offers?role=SELLER`}>
        <span>받은 가격제안 {offerCounts[item.listingId]}건</span><span aria-hidden="true">›</span>
      </Link>}
      <div className="flex flex-wrap gap-2">
        {!item.deletedAt && <Link className={buttonClass('secondary')} to={`/sell/${item.listingId}/edit`}>{item.status === 'AVAILABLE' ? '수정' : '설명 수정'}</Link>}
        {!item.deletedAt && item.status === 'AVAILABLE' && <Button variant="secondary" onClick={() => { setActionError(null); setConfirmation({ item, action: 'hide' }) }}>숨기기</Button>}
        {item.status === 'AVAILABLE' && <Button variant="danger" onClick={() => { setActionError(null); setConfirmation({ item, action: 'remove' }) }}>삭제</Button>}
        {reactivation && !suspensionMessage && <Button variant="accent" disabled={sellerStatus !== 'ACTIVE' || sessionStarted} onClick={() => { setActionError(null); setConfirmation({ item, action: 'reactivate' }) }}>다시 판매하기</Button>}
      </div>
      {reactivation && reactivationMessage && <p className="text-xs text-ink-secondary">{reactivationMessage}</p>}
      </li>
    })}</ul>}
    {view !== 'sold' && page?.nextCursor && <Button variant="secondary" busy={more} onClick={() => void loadMore()}>매물 더 보기</Button>}
    <Modal open={!!confirmation} onClose={() => { if (!busy) setConfirmation(null) }} title={confirmation ? actionLabels[confirmation.action] : '매물 관리'}>
      <p className="mb-3 font-bold">{confirmation?.item.performanceTitle}</p>
      <p className="mb-4 text-sm">{confirmation?.action === 'remove' ? '삭제한 매물은 복구할 수 없으며 내 매물 목록에서도 사라집니다. 잠시 내리는 것이라면 숨기기를 쓰세요.' : confirmation?.action === 'hide' ? '공개 목록에서 숨깁니다. 공연 시작 전에는 다시 판매할 수 있습니다.' : '다시 공개하면 자동구매 조건과 매칭되어 바로 거래될 수 있습니다.'}</p>
      {!!actionError && <ErrorState error={actionError} action={actionError instanceof ApiError && actionError.status === 409 ? <Button onClick={() => { setConfirmation(null); setRetry((value) => value + 1) }}>최신 목록 다시 불러오기</Button> : undefined} />}
      <div className="mt-4 flex gap-2"><Button variant="secondary" disabled={busy} onClick={() => setConfirmation(null)}>취소</Button><Button variant={confirmation?.action === 'remove' ? 'danger' : 'primary'} busy={busy} disabled={(confirmation?.action === 'reactivate' && sellerStatus !== 'ACTIVE') || (actionError instanceof ApiError && actionError.status === 409)} onClick={() => void act()}>{confirmation ? actionLabels[confirmation.action] : '확인'}</Button></div>
    </Modal>
  </div>
}
