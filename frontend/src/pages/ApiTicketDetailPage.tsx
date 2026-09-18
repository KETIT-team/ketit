import { useState } from 'react'
import { Link, Navigate, useParams } from 'react-router'
import { useListingDetail } from '../api/useListingDetail'
import { useAuth } from '../auth/AuthProvider'
import { won } from '../data/mockData'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import titleWithoutVenue from '../features/market/performanceTitle'

const deliveryInfo = {
  PIN: { label: '모바일 PIN', hint: '예매처 링크 또는 PIN 전달', fee: 0 },
  ONSITE: { label: '현장 전달', hint: '공연장에서 직접 수령', fee: 0 },
  SHIPPING: { label: '실물 배송', hint: '등기 배송', fee: 3000 },
  OTHER: { label: '기타 방식', hint: '판매자와 전달 방법 확인', fee: 0 },
} as const

const statusLabel = {
  AVAILABLE: '구매 가능', RESERVED: '예약 중', PAYMENT_PENDING: '결제 진행 중',
  SUSPENDED_BY_POLICY: '판매 중지', SOLD: '판매 완료',
} as const

const dateTime = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul', dateStyle: 'long', timeStyle: 'short',
})

export default function ApiTicketDetailPage() {
  const { ticketId } = useParams()
  const { token } = useAuth()
  const listingId = ticketId && /^\d+$/.test(ticketId) ? Number(ticketId) : null
  const { data, loading, error, notFound } = useListingDetail(listingId, token)
  const [deliveryIndex, setDeliveryIndex] = useState(0)

  if (listingId === null || notFound) return <Navigate to="/" replace />
  if (loading) return <LoadingState message="매물 상세를 불러오는 중이에요." />
  if (error || !data) return <ErrorState error={error} title="매물을 불러오지 못했어요." action={<Link className="inline-flex min-h-11 items-center font-bold text-green-deep" to="/">마켓으로 돌아가기</Link>} />

  const { listing, performance } = data
  const selectedDelivery = listing.delivery[deliveryIndex] ?? listing.delivery[0]
  const selectedDeliveryInfo = deliveryInfo[selectedDelivery]
  const available = listing.status === 'AVAILABLE'
  const seat = listing.seatType === 'STANDING'
    ? `${listing.seatGrade} · 입장번호 ${listing.entryNo?.join(', ') ?? '-'}`
    : [listing.seatGrade, listing.floor ? `${listing.floor}층` : '', listing.zone, listing.rowNo ? `${listing.rowNo}열` : '', listing.seatNumbers?.length ? `${listing.seatNumbers.join(', ')}번` : ''].filter(Boolean).join(' ')
  const discountRate = listing.discountRate ?? Math.floor(((listing.faceValue - listing.currentUnitPrice) * 100) / listing.faceValue)
  const total = listing.currentUnitPrice * listing.quantity + (selectedDeliveryInfo?.fee ?? 0)

  return <div className="flex flex-col gap-5">
    <h1 className="sr-only">티켓 상세</h1>
    <div className="grid gap-6 md:grid-cols-[320px_1fr]">
      <div className="relative -mx-4 grid h-[268px] place-items-center overflow-hidden bg-ink md:mx-0 md:h-auto md:self-start md:rounded-md">
        {performance.posterUrl ? <><div aria-hidden="true" className="absolute inset-0 scale-125 bg-cover bg-center opacity-45 blur-xl" style={{ backgroundImage: `url(${performance.posterUrl})` }} /><img src={performance.posterUrl} alt={`${performance.title} 포스터`} width={320} height={480} className="relative aspect-[2/3] h-[236px] w-auto rounded-md object-cover shadow-md md:h-auto md:w-full" /></> : <div className="grid aspect-[2/3] h-[236px] place-items-center rounded-md bg-soft px-6 text-center text-sm font-bold text-ink-secondary md:h-auto md:w-full">포스터 준비 중</div>}
      </div>

      <div className="flex min-w-0 flex-col gap-5">
        <header>
          <span className={`inline-flex rounded-pill px-2.5 py-1 text-xs font-bold ${available ? 'bg-green-soft text-green-deep' : 'bg-soft text-ink-secondary'}`}>{statusLabel[listing.status]}</span>
          <p className="mt-3 text-xs font-bold text-green-deep">{performance.genre}</p>
          <h2 className="mt-1 text-xl font-extrabold tracking-[-0.035em] text-ink">{titleWithoutVenue(performance.title, performance.venueName)}</h2>
          <p className="mt-2 text-sm text-ink-secondary">{dateTime.format(new Date(listing.sessionStartsAt))} · {performance.venueName}</p>
        </header>

        <div>
          <p className="text-sm text-ink-secondary line-through">1매 정가 {won(listing.faceValue)}</p>
          <p className="flex items-baseline gap-2"><strong className="text-2xl font-extrabold text-ink">{won(listing.currentUnitPrice)}</strong><span className="text-sm font-bold text-green-deep">-{discountRate}%</span><span className="text-xs text-ink-secondary">1매 기준</span></p>
          {listing.type === 'DUTCH' && <div className="mt-2 rounded-md border border-orange bg-orange-soft p-3 text-xs text-ink"><strong>실시간 인하 중</strong>{listing.dutch?.nextUnitPrice && listing.dutch.nextDropAt ? <p className="mt-1">{dateTime.format(new Date(listing.dutch.nextDropAt))}에 {won(listing.dutch.nextUnitPrice)}으로 내려가요.</p> : <p className="mt-1">현재 최저가에 도달했어요.</p>}</div>}
        </div>

        <dl className="grid grid-cols-2 gap-2 sm:grid-cols-3">
          <div className="rounded-md bg-soft p-3 sm:col-span-2"><dt className="text-xs text-ink-secondary">좌석</dt><dd className="mt-0.5 text-sm font-semibold text-ink">{seat}</dd></div>
          <div className="rounded-md bg-soft p-3"><dt className="text-xs text-ink-secondary">매수</dt><dd className="mt-0.5 text-sm font-semibold text-ink">{listing.quantity}매{listing.sellerAttestedAdjacent ? ' · 연석 보증' : ''}</dd></div>
        </dl>

        <section aria-labelledby="delivery-title" className="flex flex-col gap-2">
          <h3 id="delivery-title" className="text-base font-extrabold text-ink">양도 방식</h3>
          <div className="flex flex-wrap gap-2">{listing.delivery.map((method, index) => { const info = deliveryInfo[method]; const selected = index === deliveryIndex; return <button key={method} type="button" aria-pressed={selected} onClick={() => setDeliveryIndex(index)} className={`flex min-h-[52px] min-w-[120px] flex-1 flex-col items-center justify-center rounded-md border-2 px-3 py-2 ${selected ? 'border-green-deep bg-green-soft' : 'border-line bg-surface'}`}><strong className="text-sm text-ink">{info.label}</strong><span className="text-xs text-ink-secondary">{info.hint}</span></button> })}</div>
        </section>

        {listing.description && <section className="rounded-md bg-soft p-4"><h3 className="text-sm font-bold text-ink">판매자 설명</h3><p className="mt-1 whitespace-pre-wrap text-sm text-ink-secondary">{listing.description}</p></section>}

        <section aria-labelledby="seller-title" className="rounded-md border border-line bg-surface p-4">
          <h3 id="seller-title" className="text-xs text-ink-secondary">판매자</h3>
          {listing.sellerId && <Link to={`/users/${listing.sellerId}`} className="inline-flex min-h-11 items-center font-bold text-green-deep">판매자 프로필 보기</Link>}
          <div className="mt-1 flex items-center justify-between gap-3"><strong className="text-sm text-ink">{listing.sellerNickname}</strong><span className="text-sm font-bold text-green-deep">{listing.sellerReviewScore === null ? '첫 거래 판매자' : `★ ${listing.sellerReviewScore.toFixed(1)}`}</span></div>
        </section>

        <dl className="rounded-md bg-soft p-4">
          <div className="flex justify-between gap-4 text-sm"><dt className="text-ink-secondary">티켓 금액</dt><dd className="font-semibold text-ink">{won(listing.currentUnitPrice)} × {listing.quantity}매</dd></div>
          <div className="mt-2 flex justify-between gap-4 text-sm"><dt className="text-ink-secondary">배송비</dt><dd className="font-semibold text-ink">{won(selectedDeliveryInfo?.fee ?? 0)}</dd></div>
          <div className="mt-3 flex items-baseline justify-between gap-4 border-t border-line pt-3"><dt className="text-sm font-bold text-ink">결제 금액</dt><dd className="text-xl font-extrabold text-ink">{won(total)}</dd></div>
        </dl>

        <div className="rounded-md bg-green-soft p-4 text-sm"><b className="text-green-deep">KETIT 에스크로 안전결제</b><p className="mt-1 text-xs text-ink">구매확정 전까지 결제 대금을 보관하며, 결제 총액은 정가를 초과할 수 없어요.</p></div>

        {available ? <div className={`grid gap-2 ${listing.offerAvailable ? 'sm:grid-cols-2' : ''}`}>
          {listing.offerAvailable && <Link to={`/tickets/${listing.listingId}/offers`} className="flex min-h-[52px] items-center justify-center rounded-md border border-line bg-surface px-4 text-sm font-bold text-ink">가격제안{listing.remainingOfferCount === null ? '' : ` · ${listing.remainingOfferCount}회 남음`}</Link>}
          <Link to={`/checkout/${listing.listingId}`} className="flex min-h-[52px] items-center justify-center rounded-md bg-ink px-4 text-base font-bold text-surface">{won(total)} 안전결제</Link>
        </div> : <p role="status" className="rounded-md bg-soft p-4 text-center text-sm font-bold text-ink-secondary">현재 {statusLabel[listing.status]} 상태라 구매할 수 없어요.</p>}
      </div>
    </div>
  </div>
}
