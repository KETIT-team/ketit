import { Link } from 'react-router'
import { won } from '../../data/mockData'
import TicketTear from './TicketTear'
import titleWithoutVenue from './performanceTitle'

/**
 * 마켓·검색 목록의 한 칸. 단위는 매물이 아니라 공연이다.
 *
 * 같은 공연의 매물이 카드 열 장으로 늘어서던 화면을 공연 한 장으로 접고, 실제 매물은 공연
 * 상세에서 연다(PERF-BROWSE-002). 공연은 검색 필터가 아니라 진입점이라는 `SRCH-FLT-001`의
 * 판단이 그대로 화면 구조가 된 것이다.
 */
export type PerformanceCardData = {
  id: string | number
  title: string
  genre: string | null
  venueName: string | null
  posterUrl: string | null
  periodLabel: string | null
  availableListingCount: number
  /** NORMAL 매물이 없으면 null. 0이나 정가로 대체하지 않는다(PERF-BROWSE-001). */
  lowestNormalPrice: number | null
  dutchListingCount: number
}

export default function PerformanceCard({ item, to }: { item: PerformanceCardData; to: string }) {
  const soldOut = item.availableListingCount === 0

  return (
    <Link
      to={to}
      className="flex gap-3 rounded-md bg-surface p-3 transition-transform hover:-translate-y-0.5 md:flex-col md:p-4"
    >
      {item.posterUrl ? (
        <img
          src={item.posterUrl}
          alt=""
          width={320}
          height={440}
          className="-my-3 -ml-3 w-24 shrink-0 self-stretch rounded-l-md object-cover md:m-0 md:aspect-[2/3] md:w-full md:self-auto md:rounded-sm"
        />
      ) : (
        <div
          aria-hidden="true"
          className="-my-3 -ml-3 w-24 shrink-0 rounded-l-md bg-soft md:m-0 md:aspect-[2/3] md:w-full md:rounded-sm"
        />
      )}
      <TicketTear className="md:-mx-4 md:my-0 md:h-px md:w-auto md:self-auto" />
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <div className="flex flex-wrap gap-1">
          <span className="rounded-pill bg-soft px-2 py-0.5 text-xs font-semibold text-ink-secondary">
            매물 {item.availableListingCount}건
          </span>
          {/* 더치는 금액이 아니라 건수다 — 현재가는 조회 시각의 함수라 목록에 실으면
              새로고침마다 값이 바뀐다(PERF-BROWSE-001). */}
          {item.dutchListingCount > 0 && (
            <span className="rounded-pill bg-orange-soft px-2 py-0.5 text-xs font-semibold">
              실시간 인하 {item.dutchListingCount}건
            </span>
          )}
        </div>
        {/* 두 줄에서 자른다. 하트를 피해 오른쪽 여백을 주자 긴 공연명이 네 줄까지 늘어져
            카드 높이가 제목 길이에 끌려다녔다. */}
        <h3 className="line-clamp-2 text-base font-bold text-ink">{titleWithoutVenue(item.title, item.venueName)}</h3>
        <p className="text-xs text-ink-secondary">
          {[item.venueName, item.periodLabel].filter(Boolean).join(' · ') || '공연장 정보 없음'}
        </p>
        <div className="mt-auto pt-1">
          {item.lowestNormalPrice !== null ? (
            <p className="text-lg font-bold text-ink">
              {won(item.lowestNormalPrice)}
              <span className="ml-1 text-xs font-normal text-ink-secondary">부터</span>
            </p>
          ) : (
            <p className="text-lg font-bold text-ink-secondary">
              {soldOut ? '판매 중인 매물 없음' : '가격 확인'}
            </p>
          )}
        </div>
      </div>
    </Link>
  )
}
