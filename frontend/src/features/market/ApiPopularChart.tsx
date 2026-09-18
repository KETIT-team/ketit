import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { catalogApi, type PopularPerformances } from '../../api/catalog'
import { won } from '../../data/mockData'
import { Skeleton } from '../common/Skeleton'
import titleWithoutVenue from './performanceTitle'

/**
 * 최근 많이 본 공연(`PERF-VIEW-002`).
 *
 * <p>제목이 `실시간 인기차트`가 아니다. 이 목록의 근거는 **로그인 회원의 조회 수** 하나이고
 * 창은 서버가 알려주는 시간(`windowHours`)이다. 시간 감쇠·전환율·급상승 가중치가 없으므로
 * `실시간 인기`라고 부르면 하지 않는 일을 약속하는 것이 된다 —
 * `frontend/CLAUDE.md`의 "화면에 없는 기능을 문구로 약속하지 않는다".
 *
 * <p>순위 변동(`2계단 상승`)도 보여주지 않는다. 이전 순위를 저장하지 않아 계산할 수 없다.
 * 목업 화면은 그 값을 하드코딩하고 있었다.
 *
 * <p>비어 있으면 아무것도 그리지 않는다. 조회 기록이 없는 초기 상태에서 빈 카드가 자리를
 * 차지하면 화면이 고장난 것처럼 보인다.
 */
export default function ApiPopularChart() {
  const [data, setData] = useState<PopularPerformances | null>(null)
  const [failed, setFailed] = useState(false)

  useEffect(() => {
    const controller = new AbortController()
    catalogApi.popularPerformances(5, controller.signal)
      .then(setData)
      // **중단은 실패가 아니다.** 화면을 떠나면 우리가 취소한 것이고, 개발 모드에서는
      // effect가 두 번 돌면서 첫 요청이 항상 취소된다. 이것을 실패로 세면 두 번째 요청이
      // 성공해도 목록이 영구히 숨는다(실제로 그렇게 안 보였다).
      .catch(() => { if (!controller.signal.aborted) setFailed(true) })
    return () => controller.abort()
  }, [])

  // 실패하면 조용히 사라진다. 인기 목록은 보조 정보이고, 이것 때문에 홈에 오류를 띄우면
  // 정작 볼 수 있는 매물 목록까지 못 읽는다.
  if (failed) return null

  if (!data) {
    return (
      <section className="grid gap-3 rounded-lg bg-ink p-4 sm:p-6">
        <p role="status" className="sr-only">많이 본 공연을 불러오는 중이에요.</p>
        <Skeleton className="h-6 w-40 bg-white/15" />
        {[0, 1, 2].map((row) => <Skeleton key={row} className="h-12 w-full bg-white/10" />)}
      </section>
    )
  }

  if (data.items.length === 0) return null

  return (
    <section aria-labelledby="popular-heading" className="grid gap-3 rounded-lg bg-ink p-4 text-white sm:p-6">
      <div>
        <h2 id="popular-heading" className="text-xl font-extrabold">많이 본 공연</h2>
        <p className="mt-1 text-xs text-white/70">최근 {data.windowHours}시간 기준이에요.</p>
      </div>
      <ol className="grid gap-1">
        {data.items.map((item, index) => (
          <li key={item.performanceId}>
            <Link
              to={`/performances/${item.performanceId}`}
              className="grid grid-cols-[2rem_2.75rem_minmax(0,1fr)_auto] items-center gap-3 rounded-md px-2 py-2 transition-colors duration-200 ease-out hover:bg-white/10 focus-visible:bg-white/10 sm:grid-cols-[2.5rem_3.25rem_minmax(0,1fr)_auto]"
            >
              <strong className="text-center text-xl tabular-nums">{index + 1}</strong>
              {item.posterUrl
                ? <img src={item.posterUrl} alt="" width={52} height={68} className="aspect-[3/4] w-full rounded-sm object-cover" />
                : <span aria-hidden="true" className="aspect-[3/4] w-full rounded-sm bg-white/15" />}
              <span className="min-w-0">
                <span className="block truncate text-sm font-bold sm:text-base">{titleWithoutVenue(item.title, item.venueName)}</span>
                <span className="mt-0.5 block truncate text-xs text-white/65">{item.venueName}</span>
              </span>
              <span className="text-right">
                <span className="block text-sm font-bold tabular-nums">{won(item.lowestUnitPrice)}부터</span>
                <span className="mt-0.5 block text-xs text-white/60 tabular-nums">매물 {item.listingCount}건</span>
              </span>
            </Link>
          </li>
        ))}
      </ol>
    </section>
  )
}
