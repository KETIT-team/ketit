import { Link } from 'react-router'
import { won } from '../../data/mockData'
import PosterImage from '../common/PosterImage'
import { floorLabel } from '../common/floorLabel'
import { zoneLabel } from '../common/zoneLabel'
import { countdown, presentation, type DutchItem } from './model'

/** 좌석 한 줄. 모든 카드가 같은 문장을 써야 카드끼리 갈라지지 않는다. */
function seatLine(item: DutchItem) {
  const seat = [item.seatGrade, item.floor ? floorLabel(item.floor) : '', zoneLabel(item.zone), item.rowNo ? `${item.rowNo}열` : '']
    .filter(Boolean).join(' · ')
  return `${seat} · ${item.quantity}매`
}

/**
 * 이 구획의 본문 한 줄 — `다음 174,000원 · 00:42:10`. 승인 시안(`prototype_04_lastcall.html`의
 * `dutch-card`)이 카드의 절반을 여기에 쓰고, `frontend/DESIGN.md`가 인하 예고를
 * `{color.green-deep}` 글자로 못박았다.
 *
 * 서버가 준 `nextUnitPrice`를 그대로 적는다 — 프론트가 다음 가격을 계산하지 않는다는 규칙은
 * 현재가와 똑같이 여기에도 적용된다(`home-dutch/README.md`).
 */
function dropLine(item: DutchItem, state: ReturnType<typeof presentation>) {
  if (state.remaining === null || item.dutch.nextUnitPrice === null) return state.label
  return `다음 ${won(item.dutch.nextUnitPrice)} · ${countdown(state.remaining)}`
}

/**
 * 더 내려갈 곳이 없는 매물. 서버가 다음 가격과 다음 시각을 둘 다 비우면 그 뜻이다.
 *
 * **여기에 진행 막대를 두지 않는다**(2026-09-23). 2026-09-22에는 `정가 → 최저가` 구간의
 * 진행률을 막대로 그렸는데, 그 막대가 하는 말이 정확히 "아직 이만큼 더 내려갈 수 있다"라서
 * 홈에서 가장 잘 보이는 자리에 바닥까지의 거리를 정량으로 방송했다. 자동인하는 기다림에
 * 위험이 있어야 성립하는 방식인데 그 막대는 기다릴 이유를 친절하게 알려 준다.
 *
 * 이 앱은 다른 어디에서도 `floorPrice` 금액을 찍지 않는다(상세 화면도 `다음 가격`과
 * 최저가 도달 여부만 말한다) — 바닥을 드러내던 요소는 그 막대 하나뿐이었다.
 *
 * 막대를 "다음 인하까지 남은 시간"으로 바꾸는 안도 있었지만 응답에 인하 간격이 없어
 * (`floorPrice`·`nextUnitPrice`·`nextDropAt`뿐) 채울 비율을 낼 수 없다. countdown 줄이
 * "값이 살아서 내려간다"를 이미 말하므로 막대 없이 간다.
 */
function atFloor(item: DutchItem) {
  return item.dutch.nextDropAt === null && item.dutch.nextUnitPrice === null
}

/**
 * `자동인하 티켓` 카드 하나. 홈 구획과 전체보기(`/dutch`)가 같은 것을 쓴다.
 *
 * **가격은 서버가 준 `currentUnitPrice`를 그대로 그린다.** 클라이언트는 남은 시간만 센다 —
 * 카운트다운이 0이 되면 `presentation`이 `가격 확인 중`으로 바꾸고, 새 가격을 가져오는 것은
 * 이 카드를 그리는 화면의 몫이다(홈은 목록 전체를 다시 조회한다).
 *
 * @param serverNow 서버 기준 현재 시각(ms). 화면이 `pricedAt`으로 보정한 값을 넘긴다
 */
export default function DutchCard({ item, serverNow, preview = false, detailPath = (id) => `/tickets/${id}` }: {
  item: DutchItem
  serverNow: number
  preview?: boolean
  /** 기존 HTML 샘플 상세의 문자열 ID 연결에만 preview에서 사용한다. */
  detailPath?: (id: number) => string
}) {
  const state = presentation(item.dutch, serverNow)
  return <li className="min-w-0">
    <Link to={detailPath(item.listingId)} reloadDocument={preview} className="flex min-w-0 items-stretch gap-3 overflow-hidden rounded-lg border border-line bg-surface p-3 text-ink transition-[border-color,transform] hover:-translate-y-0.5 hover:border-green focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-green-deep">
      <PosterImage src={item.posterUrl} alt={`${item.performanceTitle} 포스터`} width={120} height={160} className="aspect-[3/4] w-20 shrink-0 self-start rounded-md bg-soft object-cover" />
      <div className="flex min-w-0 flex-1 flex-col">
        <h3 className="line-clamp-1 break-words text-[13px] font-medium leading-[1.42] text-ink-secondary [overflow-wrap:anywhere]">{item.performanceTitle}</h3>
        <p className="line-clamp-1 break-words text-[11.5px] text-muted [overflow-wrap:anywhere]">{seatLine(item)}</p>
        <p className="mt-1 flex flex-wrap items-baseline gap-x-2 gap-y-1 tabular-nums">
          <strong className="text-[19px] font-extrabold leading-tight">{won(item.currentUnitPrice)}</strong>
          {/* 배지는 가격 바로 옆에 둔다. 정가를 사이에 끼우면 375px에서 배지만 다음 줄로
              밀려 혼자 한 줄을 차지했다. 줄이 모자라면 덜 중요한 정가가 밀려야 한다. */}
          {item.discountRate > 0 && <span className="rounded-sm bg-green-deep px-1.5 py-0.5 text-[11px] font-extrabold leading-none text-white">{item.discountRate}% 인하</span>}
          <s className="text-[11.5px] font-normal text-muted">정가 {won(item.faceValue)}</s>
        </p>
        {/* 이 구획이 파는 것은 "얼마인가"가 아니라 "얼마로, 언제 내려가는가"다. 값이 아직
            확정되지 않은 상태(`가격 확인 중`)도 같은 자리에 같은 크기로 적는다 — 상태마다
            줄이 생겼다 없어지면 1초마다 카드 높이가 흔들린다.

            바닥에 닿은 매물은 문장 대신 배지다. `최저가 도달`은 완료형이라 "끝났다"로
            읽히는데, 사는 쪽에서 이 상태의 뜻은 "이게 바닥값이라 더 기다릴 것이 없다"라서
            기다림을 끝내는 신호여야 한다. 이 상태를 아예 숨기지는 않는다 — 숨기면 가격만
            덩그러니 남아 오지 않을 인하를 기다리게 된다. */}
        <p className="mt-1 flex min-h-[1.15em] items-center text-[11.5px] font-semibold leading-tight text-green-deep tabular-nums">
          {atFloor(item)
            ? <span className="rounded-pill bg-green-soft px-2 py-0.5 leading-none">최저가</span>
            : dropLine(item, state)}
        </p>
      </div>
    </Link>
  </li>
}
