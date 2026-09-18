import { Link } from 'react-router'
import type { ListingSearchItem } from '../../api/useListingSearch'
import { won } from '../../data/mockData'
import TicketTear from './TicketTear'
import titleWithoutVenue from './performanceTitle'

const deliveryLabel: Record<string, string> = {
  PIN: '모바일 PIN',
  ONSITE: '현장 전달',
  SHIPPING: '실물 배송',
  OTHER: '기타',
}

/**
 * `compact`는 데스크톱에서도 가로 배치를 유지한다. 기본값(그리드)은 md 이상에서 세로로
 * 뒤집혀 포스터가 `aspect-[2/3] w-full`이 되는데, 챗봇 답의 가로 캐러셀에서는 그 규칙이
 * 카드를 360×685px로 키운다 — 대화 한 턴이 화면을 다 먹는다.
 *
 * `withinPerformance`는 공연 상세 안에서 쓴다. 거기서는 포스터와 공연명이 화면 위쪽에
 * 이미 있고 모든 카드가 같은 값이라, 다시 그리면 정작 카드를 가르는 좌석·가격이 묻힌다.
 */
export default function ApiListingCard({
  item,
  compact,
  withinPerformance = false,
}: {
  item: ListingSearchItem
  compact?: boolean
  withinPerformance?: boolean
}) {
  const date = new Intl.DateTimeFormat('ko-KR', {
    month: 'numeric', day: 'numeric', weekday: 'short', hour: '2-digit', minute: '2-digit',
  }).format(new Date(item.sessionStartsAt))
  const seat = item.seatType === 'STANDING'
    ? `${item.seatGrade} ${item.zone ?? ''}`.trim()
    : [item.seatGrade, item.floor ? `${item.floor}층` : '', item.zone, item.rowNo ? `${item.rowNo}열` : ''].filter(Boolean).join(' ')
  const delivery = item.delivery.map((value) => deliveryLabel[value] ?? value).join(', ')
  const discount = item.faceValue > 0 ? Math.round((1 - item.unitPrice / item.faceValue) * 100) : 0
  const badges = (
    <>
      {item.type === 'DUTCH' && <span className="rounded-pill bg-orange-soft px-2 py-0.5 text-xs font-semibold">실시간 인하</span>}
      {item.sellerAttestedAdjacent && <span className="rounded-pill bg-green-soft px-2 py-0.5 text-xs font-semibold text-green-deep">연석 보증</span>}
    </>
  )

  if (withinPerformance) {
    return (
      <Link
        to={`/tickets/${item.listingId}`}
        className="flex flex-col gap-1 rounded-md border border-line bg-surface p-4 transition-transform hover:-translate-y-0.5"
      >
        <div className="flex flex-wrap items-center gap-1">
          {badges}
          <span className="ml-auto text-xs font-semibold text-ink-secondary">{date}</span>
        </div>
        <h3 className="mt-1 text-lg font-extrabold tracking-[-0.02em] text-ink">{seat}</h3>
        <p className="text-xs text-ink-secondary">{item.quantity}매 · {delivery}</p>
        <div className="mt-2 flex flex-wrap items-baseline gap-x-2 gap-y-1">
          <p className="text-xl font-extrabold text-ink">{won(item.unitPrice)}</p>
          <p className="text-xs text-ink-secondary">정가 {won(item.faceValue)}</p>
          {discount > 0 && <span className="rounded-pill bg-green-soft px-2 py-0.5 text-xs font-bold text-green-deep">{discount}% 낮음</span>}
        </div>
      </Link>
    )
  }

  return (
    <Link
      to={`/tickets/${item.listingId}`}
      className={`flex gap-3 rounded-md bg-surface p-3 transition-transform hover:-translate-y-0.5 ${compact ? '' : 'md:flex-col md:p-4'}`}
    >
      {item.performance.posterUrl ? (
        <img src={item.performance.posterUrl} alt="" width={320} height={440} className={`-my-3 -ml-3 w-24 shrink-0 self-stretch rounded-l-md object-cover ${compact ? '' : 'md:m-0 md:aspect-[2/3] md:w-full md:self-auto md:rounded-sm'}`} />
      ) : (
        <div aria-hidden="true" className={`-my-3 -ml-3 w-24 shrink-0 rounded-l-md bg-soft ${compact ? '' : 'md:m-0 md:aspect-[2/3] md:w-full md:rounded-sm'}`} />
      )}
      <TicketTear className={compact ? '' : 'md:-mx-4 md:my-0 md:h-px md:w-auto md:self-auto'} />
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <div className="flex flex-wrap gap-1">{badges}</div>
        <h3 className="text-base font-bold text-ink">{titleWithoutVenue(item.performanceTitle, item.venueName)}</h3>
        <p className="truncate text-xs text-ink-secondary">{date} · {item.venueName}</p>
        <p className="text-xs text-ink-secondary">{seat} · {item.quantity}매</p>
        <div className="mt-auto">
          <p className="text-lg font-bold text-ink">{won(item.unitPrice)}</p>
          <p className="truncate text-xs text-ink-secondary">정가 {won(item.faceValue)} · {delivery}</p>
        </div>
      </div>
    </Link>
  )
}
