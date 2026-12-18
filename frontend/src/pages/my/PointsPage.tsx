import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { useAuth } from '../../auth/AuthProvider'
import { ApiError } from '../../api/client'
import { pointsWorkspace } from '../../features/points/workspace'
import { useProfileResource } from '../../features/profile/useProfileResource'
import { LoadingState, ErrorState } from '../../features/common/AsyncState'
import Button from '../../features/common/Button'
import { cardClass, EmptyNote } from '../../features/my/ui'
import { recordAt } from '../../features/common/datetime'

const reasons = { PENALTY_COMPENSATION: '판매자 페널티 보상 적립', PURCHASE_REDEMPTION: '구매 사용', REDEMPTION_REVERSED: '환불 사용분 복원' }
export default function PointsPage() {
  const { token } = useAuth()
  return <PointHistory key={token ?? 'anonymous'} token={token} />
}
type PointPage = Awaited<ReturnType<typeof pointsWorkspace.list>>
/** 창 복귀 신호가 겹쳐 들어오는 간격. bfcache 복원은 pageshow와 visibilitychange를 연달아 보낸다. */
const RETURN_DEDUPE_MS = 1000
function PointHistory({ token }: { token: string | null }) {
  const [cursors, setCursors] = useState<(string | undefined)[]>([undefined])
  const cursor = cursors[cursors.length - 1]
  // 복귀 재조회가 뒤 페이지에서 일어나면 잔액만 새로 받고 보던 페이지는 그대로 둔다.
  const balanceOnly = useRef(false)
  const shown = useRef<{ cursor: string | undefined; page: PointPage } | null>(null)
  const lastReturn = useRef(0)
  const request = useCallback(async () => {
    if (!token) throw new ApiError(401, 'UNAUTHENTICATED', '로그인이 필요합니다.')
    const last = shown.current
    const keep = balanceOnly.current && last && last.cursor === cursor ? last.page : null
    balanceOnly.current = false
    if (keep) return { balance: await pointsWorkspace.balance(token), page: keep }
    const [balance, page] = await Promise.all([pointsWorkspace.balance(token), pointsWorkspace.list(token, cursor)])
    if (page.hasNext && (!page.nextCursor || cursors.includes(page.nextCursor))) throw new ApiError(0, 'INVALID_RESPONSE', '페이지 정보를 확인할 수 없습니다.')
    shown.current = { cursor, page }
    return { balance, page }
  }, [token, cursor, cursors])
  const { data, loading, error, reload } = useProfileResource(`${token}:${cursor ?? ''}`, request, { keepData: true })
  // 새로고침 버튼·커서 오류 복구는 첫 페이지부터 다시 본다.
  const refresh = useCallback(() => { if (cursors.length === 1) void reload(); else setCursors([undefined]) }, [cursors.length, reload])
  const loadingRef = useRef(loading)
  // 화면에 새 잔액이 그려진 직후 복귀 신호가 와도 무시하지 않게 커밋과 같은 틈에 맞춘다.
  // useEffect로 두면 그려진 뒤 효과가 돌기 전까지 여전히 '불러오는 중'으로 보여 복귀가 버려졌다.
  useLayoutEffect(() => { loadingRef.current = loading }, [loading])
  useEffect(() => {
    // 창 복귀는 한 번만 센다. focus까지 들으면 알림 한 번 보고 돌아올 때 요청이 2~3번 겹친다.
    const returned = () => {
      const now = Date.now()
      if (loadingRef.current || now - lastReturn.current < RETURN_DEDUPE_MS) return
      lastReturn.current = now
      balanceOnly.current = cursors.length > 1
      void reload()
    }
    const visible = () => { if (document.visibilityState === 'visible') returned() }
    const pageshow = (event: PageTransitionEvent) => { if (event.persisted) returned() }
    window.addEventListener('pageshow', pageshow)
    document.addEventListener('visibilitychange', visible)
    return () => { window.removeEventListener('pageshow', pageshow); document.removeEventListener('visibilitychange', visible) }
  }, [cursors.length, reload])
  const status = error instanceof ApiError ? error.status : undefined
  return <div className="grid w-full gap-5">
    <div className="flex flex-wrap items-center justify-end gap-3"><h1 className="sr-only">포인트 내역</h1><Button variant="secondary" disabled={loading} onClick={refresh}>새로고침</Button></div>
    {loading && !data && <LoadingState message="포인트를 불러오는 중이에요." />}
    {!!error && <ErrorState error={error} title={status === 403 ? '조회 권한이 없습니다.' : '포인트를 불러오지 못했어요.'} action={status === 401 ? <Link className="inline-flex min-h-11 items-center font-bold" to="/login" state={{ from: '/my/points' }}>다시 로그인</Link> : status === 403 ? <Link className="inline-flex min-h-11 items-center font-bold" to="/my">마이페이지로</Link> : <Button onClick={status === 400 || status === 422 ? refresh : () => void reload()}>{status === 400 || status === 422 ? '첫 페이지부터 다시 조회' : '다시 불러오기'}</Button>} />}
    {data && <>
      <section className={`${cardClass} grid gap-2`} aria-label="포인트 잔액" aria-busy={loading}><h2 className="text-sm font-bold text-ink-secondary">보유 포인트</h2><p className="text-3xl font-extrabold tabular-nums">{data.balance.toLocaleString('ko-KR')} P</p><p className="text-sm text-ink-secondary">결제·취소 처리 완료 후 잔액과 내역에 반영됩니다.</p></section>
      <section aria-label="포인트 거래 내역" className="grid gap-3"><h2 className="text-base font-extrabold">최근 내역</h2>
        {!data.page.items.length && <EmptyNote>포인트 내역이 없습니다.</EmptyNote>}
        {/* 건마다 카드를 세우면 20줄이 계단처럼 보인다. 한 표면 안에서 divide-y로 나눈다 —
            MY 메뉴(`MenuGroup`)가 쓰는 것과 같은 방식이다. */}
        {!!data.page.items.length && <ol className="divide-y divide-line-subtle overflow-hidden rounded-md bg-surface shadow-sm">{data.page.items.map(item => <li key={item.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
          <div className="min-w-0"><h3 className="text-sm font-bold">{reasons[item.reason] ?? '포인트 변동'}</h3><time className="text-xs text-ink-secondary" dateTime={item.createdAt}>{recordAt(item.createdAt)}</time></div>
          <p className={`whitespace-nowrap text-base font-bold tabular-nums ${item.amount > 0 ? 'text-brand-green' : 'text-ink'}`}>{item.amount > 0 ? '+' : ''}{item.amount.toLocaleString('ko-KR')} P</p>
        </li>)}</ol>}
      </section>
    </>}
    {/* 넘길 것이 없으면 페이지 줄을 그리지 않는다. 0건 목록 아래 `이전 · 1페이지 · 다음`은
        누를 수 없는 컨트롤을 셋이나 두면서 아무것도 알려 주지 않는다. */}
    {(cursors.length > 1 || !!data?.page.hasNext) && <nav aria-label="포인트 페이지" className="flex flex-wrap items-center justify-between gap-3"><Button variant="secondary" disabled={loading || !!error || cursors.length === 1} onClick={() => setCursors(old => old.slice(0, -1))}>이전 페이지</Button><span role="status">{cursors.length}페이지</span><Button variant="secondary" disabled={loading || !data?.page.hasNext} onClick={() => { if (data?.page.nextCursor) setCursors(old => [...old, data.page.nextCursor!]) }}>다음 페이지</Button></nav>}
  </div>
}
