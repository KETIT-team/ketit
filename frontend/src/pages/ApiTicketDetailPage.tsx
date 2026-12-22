import { performanceTitle } from '../features/market/performanceTitle'
import { useState } from 'react'
import { Link, useLocation, useParams } from 'react-router'
import { useListingDetail } from '../api/useListingDetail'
import { usePerformanceViewLog } from '../api/usePerformanceViewLog'
import { useAuth } from '../auth/AuthProvider'
import { won } from '../data/mockData'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import PosterImage from '../features/common/PosterImage'
import { posterImageUrl } from '../features/common/posterImageUrl'
import { ShieldIcon } from '../AppShell/icons'
import { useBackBarParent } from '../AppShell/backBarParent'
import { chatSearchReturnTo } from '../AppShell/chatSearchReturnTo'
import { atFloor } from '../features/home-dutch/model'
import DutchPriceBlock from '../features/ticket/DutchPriceBlock'
import { sessionAt } from '../features/common/datetime'
import { seatLabel } from '../features/ticket/seatLabel'
import { listingStatusLabel } from '../features/ticket/listingStatus'
import { useAcceptedOffer } from '../features/ticket/useAcceptedOffer'
import { formatSeoul } from '../features/common/datetime'

const deliveryInfo = {
  PIN: { label: '모바일 PIN', fee: 0 },
  ONSITE: { label: '현장 전달', fee: 0 },
  SHIPPING: { label: '배송', fee: 3000 },
  OTHER: { label: '직접 협의', fee: 0 },
} as const

const statusLabel = listingStatusLabel


export default function ApiTicketDetailPage() {
  const { ticketId } = useParams()
  const location = useLocation()
  const { token, user } = useAuth()
  const listingId = ticketId && /^\d+$/.test(ticketId) ? Number(ticketId) : null
  const { data, loading, error, notFound, reload, refresh } = useListingDetail(listingId, token)
  // 티켓을 본 것도 그 공연을 본 것이다(`PERF-VIEW-001`). 홈 카드는 공연 상세를 거치지 않고
  // 여기로 온다 — 기록하지 않으면 홈에서 본 공연이 최근 본 공연에 남지 않는다.
  usePerformanceViewLog(data?.listing.performanceId ?? null)
  // 내 가격제안이 수락되어 예약된 매물이면 결제로 보낸다(OFFER-RESV-001). 수락 알림을 놓친 사람이 여기로 온다.
  const acceptedOffer = useAcceptedOffer(token, listingId, data?.listing.status === 'RESERVED')
  // 챗봇 결과에서 온 경우에만 대화로 돌려보낸다. 직접·검색 진입은 종전처럼 공연 상세가 상위다.
  useBackBarParent(chatSearchReturnTo(location.state) ?? (data ? `/performances/${data.listing.performanceId}` : null))
  // 자동인하로 가격이 내려간 것을 이 화면에 머무는 동안 본 적이 있는지. 처음 받은 가격에는
  // 움직임도 안내도 붙이지 않는다 — 들어오자마자 "내려갔어요"라고 하면 거짓말이다.
  const [seenPrice, setSeenPrice] = useState<number | null>(null)
  const [dropNotice, setDropNotice] = useState('')
  const price = data?.listing.currentUnitPrice ?? null
  if (price !== null && price !== seenPrice) {
    if (seenPrice !== null && price < seenPrice) setDropNotice(`가격이 ${won(price)}으로 내려갔어요.`)
    setSeenPrice(price)
  }

  // 없는 매물은 홈으로 튕기지 않고 그 자리에서 말한다. 찜·최근 본·알림에서 들어온 사람은
  // 링크가 낡았다는 것을 모르고, 말없이 홈이 뜨면 앱이 고장 난 것처럼 보인다. 소프트 삭제된
  // 매물도 404라(`listing-api.md` 읽기 조건) 응답에 공연 번호가 없다 — 같은 공연으로 잇지
  // 못하고 검색으로 보낸다. 판매 완료는 404가 아니라 본문의 상태 분기가 맡는다.
  if (listingId === null || notFound) return <div role="status" className="flex flex-col items-center gap-1 rounded-md bg-surface px-6 py-10 text-center shadow-sm">
    <p className="text-base font-bold text-ink">판매가 끝났거나 내려간 티켓이에요</p>
    <p className="text-xs text-ink-secondary">판매자가 매물을 내렸거나 주소가 잘못됐어요.</p>
    <div className="mt-3 flex flex-wrap justify-center gap-2">
      <Link to="/search" className="inline-flex min-h-11 items-center rounded-md bg-ink px-4 text-sm font-bold text-surface">다른 티켓 찾기</Link>
      <Link to="/" className="inline-flex min-h-11 items-center rounded-md border border-line px-4 text-sm font-bold text-ink">홈으로</Link>
    </div>
  </div>
  if (loading) return <LoadingState message="티켓 정보를 불러오는 중이에요." />
  // 조회는 다시 불러도 안전하다(MOBILE_UI.md) — 네트워크가 잠깐 끊긴 사람을 마켓으로 돌려보내지 않는다.
  if (error || !data) return <ErrorState error={error} title="매물을 불러오지 못했어요." action={<div className="flex flex-wrap gap-2">
    <button type="button" onClick={reload} className="inline-flex min-h-11 items-center rounded-md bg-ink px-4 font-bold text-surface">다시 시도</button>
    <Link className="inline-flex min-h-11 items-center px-2 font-bold text-brand-green" to="/">마켓으로 돌아가기</Link>
  </div>} />

  const { listing, performance } = data
  // 전달 방법은 결제 화면이 고른다(`ApiCheckoutPage`, 기본값 첫 번째). 여기서도 고르게 했더니
  // 같은 선택이 두 번이었고, 여기서 고른 값은 결제 화면으로 넘어가지도 않았다.
  const fee = deliveryInfo[listing.delivery[0]]?.fee ?? 0
  const available = listing.status === 'AVAILABLE'
  // sellerId는 상세 응답에만 있고 비로그인은 user가 null이다 — 둘 다 있을 때만 판정한다.
  const mine = !!user && !!listing.sellerId && user.id === listing.sellerId
  const seat = seatLabel(listing)
  const discountRate = listing.discountRate ?? Math.floor(((listing.faceValue - listing.currentUnitPrice) * 100) / listing.faceValue)
  const total = listing.currentUnitPrice * listing.quantity + fee
  const dutch = listing.type === 'DUTCH' ? listing.dutch ?? null : null
  // 더 내려갈 수 있는 자동인하 매물. 구매 버튼이 "지금 사는 것"과 "기다리는 것"의 갈림길이 된다.
  const dropping = !!dutch && !atFloor(dutch)

  const row = 'flex min-h-12 items-center justify-between gap-4 py-2 text-sm'

  return <div className="flex flex-col gap-5">
    <h1 className="sr-only">티켓 상세</h1>
    <div className="grid gap-6 md:grid-cols-[320px_1fr]">
      <div className="relative -mx-4 grid h-[268px] place-items-center overflow-hidden bg-ink md:mx-0 md:h-auto md:self-start md:rounded-md">
        {/* 포스터 자리는 `PosterImage`가 진다(2026-09-23) — URL이 없을 때와 불러오기가 실패했을
            때를 구분하지 않고 같은 자리를 지킨다. 손으로 그린 `포스터 준비 중` 상자는 URL이
            없는 경우만 다뤄, 이미지가 깨지면 그대로 깨진 이미지가 남았다. 흐린 배경은 URL이
            있을 때만 깔린다 — 같은 URL이라 이미지가 실패하면 배경도 비고, 그때는 `bg-ink`가
            그대로 보인다. */}
        {performance.posterUrl && <div aria-hidden="true" className="absolute inset-0 scale-125 bg-cover bg-center opacity-45 blur-xl" style={{ backgroundImage: `url(${posterImageUrl(performance.posterUrl, 480, 'jpeg')})` }} />}
        <PosterImage src={performance.posterUrl} alt={`${performance.title} 포스터`} width={320} height={480} className="relative aspect-[2/3] h-[236px] w-auto rounded-md bg-soft object-cover shadow-md md:h-auto md:w-full" />
      </div>

      <div className="flex min-w-0 flex-col gap-6">
        <header>
          {/* 거래 방식은 스크롤하기 전에 보여야 한다. 가격 아래 블록까지 내려와야 자동인하인 줄
              알면, 첫 화면에서는 일반 매물과 구분되지 않는다. 바닥에 닿아도 방식은 그대로라
              배지는 남긴다. `구매 가능`은 달지 않는다 — 결제 버튼이 이미 그렇게 말한다. */}
          {(dutch || !available) && <div className="mb-2 flex flex-wrap gap-1.5">
            {!available && <span className="inline-flex rounded-pill bg-soft px-2.5 py-1 text-xs font-bold text-ink-secondary">{statusLabel[listing.status]}</span>}
            {dutch && <span className="inline-flex rounded-pill border border-orange bg-orange-soft px-2.5 py-1 text-xs font-bold text-ink">자동인하</span>}
          </div>}
          <h2 className="text-xl font-extrabold tracking-[-0.035em] text-balance text-ink">{performanceTitle(performance.title, performance.venueName)}</h2>
          <p className="mt-1.5 text-sm text-ink-secondary">{sessionAt(listing.sessionStartsAt)} · {performance.venueName}</p>
        </header>

        <div>
          <p className="flex flex-wrap items-baseline gap-x-2">
            <strong key={listing.currentUnitPrice} className={`text-2xl font-extrabold text-ink tabular-nums ${dropNotice ? 'price-drop' : ''}`}>{won(listing.currentUnitPrice)}</strong>
            <span className="text-sm font-bold text-brand-green">-{discountRate}%</span>
            <span className="text-sm text-ink-secondary"><span className="sr-only">1매 정가 </span><s>{won(listing.faceValue)}</s></span>
          </p>
          {listing.quantity > 1 && <p className="mt-0.5 text-xs text-ink-secondary">1매 기준 · {listing.quantity}매 합계 {won(total)}</p>}
          {dutch && <DutchPriceBlock dutch={dutch} pricedAt={listing.pricedAt} onDue={refresh} />}
          <p role="status" className="sr-only">{dropNotice}</p>
        </div>

        {/* 매물 정보는 한 표에 둔다. 예전에는 회색 상자·테두리 상자·선택 버튼이 항목마다 달라
            일곱 덩어리로 보였다. */}
        <dl className="divide-y divide-line border-y border-line">
          <div className={row}><dt className="shrink-0 text-ink-secondary">좌석</dt><dd className="text-right font-semibold text-ink">{seat}</dd></div>
          <div className={row}><dt className="shrink-0 text-ink-secondary">매수</dt><dd className="text-right font-semibold text-ink">{listing.quantity}매{listing.sellerAttestedAdjacent ? ' · 연석 보증' : ''}</dd></div>
          <div className={row}><dt className="shrink-0 text-ink-secondary">전달</dt><dd className="text-right font-semibold text-ink">{listing.delivery.map((method) => deliveryInfo[method].label).join(' · ')}</dd></div>
          <div className={row}>
            <dt className="shrink-0 text-ink-secondary">판매자</dt>
            <dd className="flex min-w-0 items-center gap-2">
              {listing.sellerId
                ? <Link to={`/users/${listing.sellerId}`} className="-my-2 inline-flex min-h-11 min-w-0 items-center truncate font-bold text-ink underline underline-offset-4">{listing.sellerNickname}</Link>
                : <strong className="truncate text-ink">{listing.sellerNickname}</strong>}
              {/* 쌓인 평점과 "아직 평점이 없음"은 다른 값이다. 둘을 같은 브랜드 초록으로 쓰면
                  실적이 없는 것이 좋은 평점처럼 보인다 — 돈을 보내기 전에 판매자를 판단하는
                  자리라 특히 그렇다. 나쁘다는 뜻도 아니므로 경고색이 아니라 중립으로 둔다. */}
              {listing.sellerReviewScore === null
                ? <span className="shrink-0 text-ink-secondary">첫 거래</span>
                : <span className="shrink-0 font-bold text-brand-green">★ {listing.sellerReviewScore.toFixed(1)}</span>}
            </dd>
          </div>
        </dl>

        {listing.description && <section aria-labelledby="description-title">
          <h3 id="description-title" className="text-sm font-bold text-ink">판매자 설명</h3>
          <p className="mt-1 whitespace-pre-wrap break-words text-sm text-ink-secondary">{listing.description}</p>
        </section>}

        {/* 내 매물에 결제·가격제안 버튼을 띄우지 않는다. 서버가 어차피 거절하지만,
            누를 수 없는 것을 큰 주 버튼으로 보여 주면 그게 왜 안 되는지를 사용자가
            눌러 본 뒤에야 알게 된다. */}
        {mine ? <p role="status" className="rounded-md bg-soft p-4 text-center text-sm font-bold text-ink-secondary">내가 등록한 매물이에요. <Link className="underline" to="/my/listings">판매 관리</Link>에서 수정하거나 받은 제안을 볼 수 있어요.</p>
        : available ? <div className="flex flex-col gap-2">
          {/* 자동인하가 성립하는 이유를 버튼 바로 위에서 한 번 말한다. 기다리면 싸지는 것만 보이면
              기다리는 쪽이 늘 옳아 보인다 — 그 사이 다른 사람이 산다는 쪽이 이 방식의 절반이다. */}
          {dropping && <p className="text-center text-xs text-ink-secondary">기다리면 더 내려가지만, 그 전에 다른 사람이 살 수 있어요.</p>}
          {/* 모바일에서는 가격제안·결제 두 버튼만 화면 바닥에 고정한다. 포스터(268px)와 자동인하
              블록이 위에 붙으면 결제 버튼이 첫 화면(412×915) 아래로 밀렸다. 같은 노드가 `md:`부터는
              본문 안으로 돌아온다 — 데스크톱은 2단이라 버튼이 첫 화면 안에 있다. 바 높이는 버튼
              52px + 위아래 여백 + safe-area이고, 본문은 크롬 표의 `padBottom`(pb-28)이 그만큼 비운다.
              결제 금액이 버튼 문구에 들어 있어 가격을 따로 되풀이하지 않는다. */}
          <div data-testid="detail-action-bar" className={`fixed inset-x-0 bottom-0 z-30 grid gap-2 border-t border-line bg-surface px-4 pt-3 pb-[max(0.75rem,env(safe-area-inset-bottom))] md:static md:z-auto md:border-0 md:bg-transparent md:p-0 ${listing.offerAvailable ? 'grid-cols-[minmax(0,2fr)_minmax(0,3fr)] md:grid-cols-2' : ''}`}>
          {listing.offerAvailable && <Link to={`/tickets/${listing.listingId}/offers`} className="flex min-h-[52px] items-center justify-center rounded-md border border-line bg-surface px-2 text-center text-sm leading-tight font-bold text-ink md:px-4">가격제안{listing.remainingOfferCount === null ? '' : ` · ${listing.remainingOfferCount}회 남음`}</Link>}
          <Link to={`/checkout/${listing.listingId}`} className="flex min-h-[52px] items-center justify-center rounded-md bg-ink px-2 text-center text-base leading-tight font-bold text-surface md:px-4">{dropping ? `지금 ${won(total)}에 안전결제` : `${won(total)} 안전결제`}</Link>
          </div>
          {/* 에스크로 안내는 버튼 아래 한 줄이다. 초록 상자로 두면 결제 버튼보다 먼저 눈에 든다. */}
          <p className="flex items-center justify-center gap-1 text-xs text-ink-secondary"><ShieldIcon className="size-3.5" />결제 대금은 구매확정까지 KETIT이 보관해요.</p>
          {/* 기다리는 쪽의 행동. 안내문이 "기다리면 내려간다"고만 하면 기다리는 방법은 새로고침뿐이다.
              가격이 내려갈 때마다 자동구매 매칭이 돈다(LIST-DUTCH-004) — 자동인하와 맞물리는 곳이 여기다. */}
          {/* 일반 매물도 같은 자리에 둔다 — 이 가격이 비싸면 "같은 좌석이 더 싸게 나오면"을 걸 곳이 여기뿐이다.
              같은 매물의 회차·좌석을 채워 연다(`?listing=`). */}
          <Link to={`/agents/new?listing=${listing.listingId}`} className="flex min-h-11 items-center justify-center text-sm font-bold text-ink underline underline-offset-4">{dropping ? '원하는 가격이 되면 자동구매' : '더 싸게 나오면 자동구매'}</Link>
        </div> : acceptedOffer ? <div className="grid gap-2">
          <p role="status" className="rounded-md bg-green-soft p-4 text-center text-sm font-bold text-ink">내 가격제안이 수락됐어요. {formatSeoul(acceptedOffer.expiresAt!, { hour: 'numeric', minute: '2-digit' })}까지 결제하지 않으면 제안이 만료돼요.</p>
          <Link to={`/checkout/${listing.listingId}?priceOfferId=${acceptedOffer.priceOfferId}`} className="flex min-h-[52px] items-center justify-center rounded-md bg-ink px-4 text-center text-base font-bold text-surface">{won(acceptedOffer.offeredPrice * listing.quantity)} 제안가 결제하기</Link>
        </div> : <div className="grid gap-2">
          <p role="status" className="rounded-md bg-soft p-4 text-center text-sm font-bold text-ink-secondary">현재 {statusLabel[listing.status]} 상태라 구매할 수 없어요.</p>
          {/* 팔린 매물은 조건을 옮겨 올 매물이 없으니 공연만 채워 연다. */}
          <Link to={`/agents/new?performance=${listing.performanceId}`} className="flex min-h-11 items-center justify-center text-sm font-bold text-ink underline underline-offset-4">이 공연 자동구매 걸기</Link>
        </div>}
      </div>
    </div>
  </div>
}
