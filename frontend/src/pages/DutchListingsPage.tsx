import { useCallback, useEffect, useState } from 'react'
import { homeDutchApi } from '../api/homeDutch'
import { useAuth } from '../auth/AuthProvider'
import { useCursorList } from '../api/useCursorList'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import Button from '../features/common/Button'
import DutchCard from '../features/home-dutch/DutchCard'
import { presentation } from '../features/home-dutch/model'
import { EmptyNote } from '../features/my/ui'

/** 한 번에 받는 행 수. 서버 상한과 같다(`LIST-DUTCH-009`). */
const PAGE_LIMIT = 100

/**
 * 홈 `자동인하 티켓`의 전체보기(`/dutch`). 같은 엔드포인트를 같은 정렬로 부르고
 * `limit`과 커서만 다르다 — 홈 구획에서 보던 순서가 여기서도 그대로 이어진다
 * (설계 `2026-09-22-home-shelf-fullview-design.md` §3).
 *
 * **필터를 두지 않는다.** 조건을 걸어 매물을 고르는 경로는 `/search`가 맡는다
 * (`src/AppShell/README.md`). 이 화면의 성격은 축 하나로 훑는 목록 — "싼 순으로 내려가는 것들"이다.
 *
 * **카운트다운이 0이 되어도 스스로 다시 조회하지 않는다.** 홈 구획은 목록이 3건이라 통째로
 * 다시 받으면 되지만, 여기서는 사용자가 넘겨 놓은 페이지가 여럿일 수 있어 통째로 받으면 보던
 * 자리를 잃는다. 대신 `presentation`이 그 카드를 `가격 확인 중`으로 바꾸고(모델의 기존 동작),
 * 목록 위의 `가격 새로고침`이 처음부터 다시 받는다. 값이 낡았다는 것을 감추지 않으면서
 * 사용자가 보던 자리를 빼앗지도 않는 쪽을 골랐다.
 */
export default function DutchListingsPage() {
  const [reloadKey, setReloadKey] = useState(0)
  const { token } = useAuth()
  const load = useCallback(
    (cursor: string | undefined, signal: AbortSignal) => homeDutchApi.list(signal, PAGE_LIMIT, cursor, token),
    [token])
  const { items, pricedAt, loading, loadingMore, error, moreError, hasNext, loadMore } = useCursorList(load, reloadKey)

  // 서버 시각으로 센다. 클라이언트 시계가 어긋나 있어도 카운트다운이 서버 기준으로 맞는다 —
  // 홈 구획이 `pricedAt`으로 offset을 잡는 것과 같은 방식이다.
  const [serverNow, setServerNow] = useState(() => Date.now())
  useEffect(() => {
    if (pricedAt === null) return
    const offset = Date.parse(pricedAt) - Date.now()
    // 효과 본문에서 바로 setState 하지 않는다. 첫 보정은 1초 뒤 첫 tick이 하며, 그 1초 동안만
    // 클라이언트 시계로 센다 — 카운트다운 한 칸도 움직이지 않는 간격이다.
    const timer = window.setInterval(() => setServerNow(Date.now() + offset), 1000)
    return () => window.clearInterval(timer)
  }, [pricedAt])

  const stale = items.some((item) => presentation(item.dutch, serverNow).due)

  if (loading) return <LoadingState message="자동인하 티켓을 불러오는 중이에요." />
  if (error) {
    return <ErrorState error={error} title="자동인하 티켓을 불러오지 못했어요."
      action={<Button onClick={() => setReloadKey((value) => value + 1)}>다시 시도</Button>} />
  }
  if (items.length === 0) {
    return <EmptyNote hint="조건을 정해 찾으려면 티켓 검색을 이용해 보세요." action={{ label: '티켓 검색', to: '/search' }}>
      지금 자동인하 티켓이 없어요
    </EmptyNote>
  }

  return <div className="grid min-w-0 gap-4">
    <h1 className="sr-only">자동인하 티켓</h1>
    {/* 낡은 가격이 하나라도 있을 때만 나온다. 늘 떠 있으면 누를 이유가 없는 버튼이 된다. */}
    {stale && <div className="flex items-center justify-between gap-3 rounded-md bg-orange-soft p-3">
      <p className="text-xs leading-5 text-ink">가격이 내려간 티켓이 있어요.</p>
      <Button variant="secondary" onClick={() => setReloadKey((value) => value + 1)}>가격 새로고침</Button>
    </div>}
    <ul className="flex min-w-0 flex-col gap-3">
      {items.map((item) => <DutchCard key={item.listingId} item={item} serverNow={serverNow} />)}
    </ul>
    {moreError
      ? <ErrorState error={moreError} title="다음 페이지를 불러오지 못했어요."
          action={<Button variant="secondary" onClick={loadMore} disabled={loadingMore}>다시 시도</Button>} />
      : hasNext && <Button variant="secondary" busy={loadingMore} onClick={loadMore}>매물 더 보기</Button>}
  </div>
}
