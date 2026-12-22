import { performanceTitle } from './performanceTitle'
import { Link } from 'react-router'
import type { RecentListingItem } from '../../api/recentListings'
import type { ListingSearchItem } from '../../api/useListingSearch'
import { won } from '../../data/mockData'
import TicketTear from './TicketTear'
import PosterImage from '../common/PosterImage'
import { sessionShort } from '../common/datetime'
import { deliveryLabel } from '../common/deliveryLabels'
import { floorLabel } from '../common/floorLabel'
import { zoneLabel } from '../common/zoneLabel'


/**
 * 회차 일시. 기본 카드와 `ApiListingRow`가 같은 포맷을 쓴다. 표기는 `datetime.sessionShort`가 정본이다 —
 * 예전 자체 포맷은 시간대를 지정하지 않아 한국 밖 브라우저에서 회차 시각이 달라졌다.
 */
const sessionDateLabel = (sessionStartsAt: string) => sessionShort(sessionStartsAt)

type SeatFields = {
  seatType: 'RESERVED' | 'STANDING'
  seatGrade: string
  floor: number | null
  zone: string | null
  rowNo: string | null
}

/** 좌석 표기. 스탠딩은 층·열이 없고, 지정석은 있는 값만 이어붙인다. */
function seatLabel(item: SeatFields) {
  return item.seatType === 'STANDING'
    ? `${item.seatGrade} ${zoneLabel(item.zone)}`.trim()
    : [item.seatGrade, item.floor ? floorLabel(item.floor) : '', zoneLabel(item.zone), item.rowNo ? `${item.rowNo}열` : ''].filter(Boolean).join(' ')
}

/**
 * `compact`는 데스크톱에서도 가로 배치를 유지한다. 기본값(그리드)은 md 이상에서 세로로
 * 뒤집혀 포스터가 `aspect-[2/3] w-full`이 되는데, 챗봇 답의 가로 캐러셀에서는 그 규칙이
 * 카드를 360×685px로 키운다 — 대화 한 턴이 화면을 다 먹는다.
 *
 * `withinPerformance`는 공연 상세 안에서 쓴다. 거기서는 포스터와 공연명이 화면 위쪽에
 * 이미 있고 모든 카드가 같은 값이라, 다시 그리면 정작 카드를 가르는 좌석·가격이 묻힌다.
 *
 * `notchClass`는 `TicketTear`의 노치 색상을 제어한다. 기본값은 `'bg-page'`로, 카드가
 * 페이지 배경에 놓을 때 노치가 구멍처럼 보인다. 카드가 흰색 컨테이너(예: 챗봇 카드) 안에
 * 놓일 때는 `'bg-surface'`를 넘겨서 노치가 컨테이너 배경과 같아지게 한다.
 */
export default function ApiListingCard({
  item,
  compact,
  withinPerformance = false,
  notchClass = 'bg-page',
  href,
  listingCount,
  actionLabel,
  state,
}: {
  item: ListingSearchItem
  compact?: boolean
  withinPerformance?: boolean
  notchClass?: string
  href?: string
  listingCount?: number
  actionLabel?: string
  state?: { returnTo?: string }
}) {
  const date = sessionDateLabel(item.sessionStartsAt)
  const seat = seatLabel(item)
  const delivery = item.delivery.map((value) => deliveryLabel(value)).join(', ')
  const discount = item.faceValue > 0 ? Math.round((1 - item.unitPrice / item.faceValue) * 100) : 0
  const badges = (
    <>
      {item.type === 'DUTCH' && <span className="rounded-pill bg-orange-soft px-2 py-0.5 text-xs font-semibold">자동인하</span>}
      {item.sellerAttestedAdjacent && <span className="rounded-pill bg-green-soft px-2 py-0.5 text-xs font-semibold text-brand-green">연석 보증</span>}
    </>
  )
  const destination = href ?? `/tickets/${item.listingId}`

  if (withinPerformance) {
    return (
      <Link
        to={destination}
        state={state}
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
          {discount > 0 && <span className="rounded-pill bg-green-soft px-2 py-0.5 text-xs font-bold text-brand-green">{discount}% 낮음</span>}
        </div>
      </Link>
    )
  }

  if (compact && actionLabel) {
    return (
      <article className="grid h-full gap-3 rounded-md border border-line bg-surface p-3 shadow-sm">
        <div className="grid grid-cols-[56px_1fr] gap-3">
          <PosterImage src={item.performance.posterUrl} alt="" width={56} height={84} className="aspect-[2/3] w-full rounded-sm object-cover" />
          <div className="min-w-0">
            <div className="flex flex-wrap gap-1">{badges}</div>
            <h3 className="line-clamp-2 text-base font-bold text-ink [overflow-wrap:anywhere]">{performanceTitle(item.performanceTitle, item.venueName)}</h3>
            <p className="mt-1 truncate text-xs text-ink-secondary">{item.venueName}</p>
          </div>
        </div>
        <p className="truncate text-xs text-ink-secondary">{listingCount && listingCount > 1 ? `매물 ${listingCount}건` : `${seat} · ${item.quantity}매`}</p>
        <div className="mt-auto grid gap-2">
          <p><strong className="text-lg font-extrabold text-ink">{won(item.unitPrice)}</strong><span className="ml-1 text-xs text-ink-secondary">{listingCount && listingCount > 1 ? '부터' : '1매 기준'}</span></p>
          <Link to={destination} state={state} className="inline-flex min-h-11 w-full items-center justify-center rounded-md bg-ink px-4 text-sm font-bold text-surface">{actionLabel}</Link>
        </div>
      </article>
    )
  }

  return (
    <Link
      to={destination}
      state={state}
      aria-label={actionLabel}
      className={`flex min-w-0 gap-3 rounded-md bg-surface p-3 transition-transform hover:-translate-y-0.5 ${compact ? '' : 'md:flex-col md:p-4'}`}
    >
      <PosterImage src={item.performance.posterUrl} alt="" width={320} height={440} className={`-my-3 -ml-3 w-24 shrink-0 self-stretch rounded-l-md object-cover ${compact ? '' : 'md:m-0 md:aspect-[2/3] md:w-full md:self-auto md:rounded-sm'}`} />
      <TicketTear className={compact ? '' : 'md:-mx-4 md:my-0 md:h-px md:w-auto md:self-auto'} notchClass={notchClass} />
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <div className="flex flex-wrap gap-1">{badges}</div>
        <h3 className="text-base font-bold text-ink">{performanceTitle(item.performanceTitle, item.venueName)}</h3>
        <p className="truncate text-xs text-ink-secondary">{date} · {item.venueName}</p>
        <p className="text-xs text-ink-secondary">{listingCount && listingCount > 1 ? `매물 ${listingCount}건` : `${seat} · ${item.quantity}매`}</p>
        <div className="mt-auto">
          <p className="text-lg font-bold text-ink">{won(item.unitPrice)}</p>
          <p className="truncate text-xs text-ink-secondary">정가 {won(item.faceValue)} · {delivery}</p>
        </div>
      </div>
    </Link>
  )
}

/**
 * `신규 티켓` 한 행. `recent-listings`는 dutch 피드와 같은 스키마라
 * `venueName`·`delivery`가 없다 — 기본 카드는 그 값을 요구하므로 그대로 못 쓴다. 매물 카드를
 * 다섯 번째로 만드는 대신 여기에 필요한 필드만 받는 변형을 둔다.
 *
 * **홈 `자동인하 티켓` 카드와 같은 골격이다**(2026-09-22) — 좌측 썸네일 + `공연명 /
 * 회차·좌석 / 가격·할인 배지·정가 / 마지막 한 줄`. 두 구획이 카드 모양으로 갈리지 않고
 * 마지막 한 줄의 내용으로만 갈린다(저기는 `다음 가격 · countdown`, 여기는 `4분 전`).
 *
 * **절취선을 뺐다.** 예전 주석은 이 리스트가 `gap-6`(24px) 세로 스택이라 `HomeShelf`의 노치
 * 규칙이 적용되지 않는다고 적혀 있었는데, 그 사이 구획이 2행 가로 스크롤(`gap-x-3`·`gap-y-4`
 * = 12px·16px)로 바뀌어 전제가 사라졌다. 카드 간격이 노치 지름 16px보다 넓어야 한다는 것이 `frontend/CLAUDE.md`의
 * 조건이고 지금은 둘 다 그보다 좁아, 이웃 카드의 노치와 붙어 모래시계로 보인다.
 */
export function ApiListingRow({ item, postedLabel }: {
  item: Pick<
    RecentListingItem,
    | 'listingId' | 'performanceTitle' | 'posterUrl' | 'sessionStartsAt' | 'type'
    | 'seatType' | 'seatGrade' | 'floor' | 'zone' | 'rowNo' | 'quantity'
    | 'faceValue' | 'currentUnitPrice' | 'discountRate'
  >
  /** `4분 전`처럼 이미 계산된 상대 시각. 카드는 시계를 모른다 — 호출부가 넘긴다. */
  postedLabel: string
}) {
  const date = sessionDateLabel(item.sessionStartsAt)
  const seat = seatLabel(item)

  return (
    <Link
      to={`/tickets/${item.listingId}`}
      /*
        `relative`는 장식이 아니라 아래 `sr-only`를 이 행 안에 가두는 장치다. `sr-only`는
        `position: absolute`인데 이 행이 static이면 컨테이닝 블록이 body까지 올라간다. 그러면
        이 행을 담은 가로 스크롤러(`RecentListingsSection`의 `overflow-x-auto`)가 잘라내지
        못하고, 스크롤러 밖 오른쪽 정지 위치에 그대로 남아 문서 폭을 늘린다. 360px 화면에서
        문서가 609px가 됐고, 뷰포트 기준으로 폭을 잡는 `MobileBottomNav`(`w-full`)까지 같이
        넘쳐 하단 탭 다섯 개가 화면 밖으로 밀렸다.
      */
      className="relative flex min-w-0 items-stretch gap-3 rounded-lg border border-line bg-surface p-3 text-ink transition-[border-color,transform] hover:-translate-y-0.5 hover:border-green focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-green-deep"
    >
      <PosterImage src={item.posterUrl} alt="" width={120} height={160} className="aspect-[3/4] w-16 shrink-0 self-start rounded-md bg-soft object-cover" />
      <div className="flex min-w-0 flex-1 flex-col">
        <h3 className="line-clamp-1 break-words text-[13px] font-medium leading-[1.42] text-ink-secondary [overflow-wrap:anywhere]">{item.performanceTitle}</h3>
        <p className="line-clamp-1 break-words text-[11.5px] text-muted [overflow-wrap:anywhere]">{date} · {seat} · {item.quantity}매</p>
        <p className="mt-1 flex flex-wrap items-baseline gap-x-2 gap-y-1 tabular-nums">
          <strong className="text-[19px] font-extrabold leading-tight">{won(item.currentUnitPrice)}</strong>
          {item.type === 'DUTCH' && <span className="rounded-pill bg-orange-soft px-2 py-0.5 text-[11px] font-semibold leading-none">자동인하</span>}
          {item.discountRate > 0 && <span className="rounded-sm bg-green-deep px-1.5 py-0.5 text-[11px] font-extrabold leading-none text-white">{item.discountRate}% 인하</span>}
          <s className="text-[11.5px] font-normal text-muted">정가 {won(item.faceValue)}</s>
        </p>
        {/* 이 구획이 파는 것은 "언제 올라왔나"다. 자동인하 카드가 마지막 줄에 `다음 가격 ·
            countdown`을 두는 자리와 같은 자리다. 초록이 아닌 이유는 이것이 행동 신호가
            아니라 사실이기 때문이다 — 초록은 값이 내려간다는 뜻으로 이미 쓰고 있다. */}
        <p className="mt-1 text-[11.5px] leading-tight text-muted">{postedLabel}</p>
      </div>
      <span className="sr-only">매물 보기</span>
    </Link>
  )
}
