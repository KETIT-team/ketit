import { useEffect, useMemo, useState } from 'react'
import { useNavigate } from 'react-router'
import { catalogApi } from '../api/catalog'
import { tradeApi, type PaymentMethod } from '../api/commerce'
import type { PerformanceSummary } from '../api/types'
import { useAuth } from '../auth/AuthProvider'
import Button from '../features/common/Button'
import { ErrorState, FieldErrors, LoadingState } from '../features/common/AsyncState'
import titleWithoutVenue from '../features/market/performanceTitle'

const inputClass = 'min-h-[44px] rounded-md border border-line bg-surface px-3 text-base text-ink'
const futureLocal = (minutes: number) => {
  const date = new Date(Date.now() + minutes * 60_000)
  date.setMinutes(date.getMinutes() - date.getTimezoneOffset())
  return date.toISOString().slice(0, 16)
}

export default function ApiAgentCreatePage() {
  const { token } = useAuth()
  const navigate = useNavigate()
  const [performances, setPerformances] = useState<PerformanceSummary[]>([])
  const [methods, setMethods] = useState<PaymentMethod[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<unknown>(null)
  const [saving, setSaving] = useState(false)
  const [performanceId, setPerformanceId] = useState('')
  const [paymentMethodId, setPaymentMethodId] = useState('')
  const [maxUnitPrice, setMaxUnitPrice] = useState('')
  const [quantity, setQuantity] = useState('1')
  const [expiresAt, setExpiresAt] = useState(() => futureLocal(60))
  const [seatType, setSeatType] = useState('')
  const [adjacentOnly, setAdjacentOnly] = useState(false)

  useEffect(() => {
    let active = true
    if (!token) return
    Promise.all([catalogApi.performances({ limit: 100 }), tradeApi.paymentMethods(token)])
      .then(([performancePage, methodPage]) => {
        if (!active) return
        setPerformances(performancePage.items)
        setMethods(methodPage.items.filter((method) => method.status === 'ACTIVE' && method.revocation === 'NONE'))
      })
      .catch((cause) => { if (active) setError(cause) })
      .finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [token])

  const selectedPerformance = useMemo(
    () => performances.find((performance) => performance.id === Number(performanceId)),
    [performanceId, performances],
  )

  async function submit(event: React.FormEvent) {
    event.preventDefault()
    if (!token) return
    setSaving(true); setError(null)
    try {
      await tradeApi.createAutomaticPurchase(token, {
        performanceId: Number(performanceId), sessionId: null,
        maxUnitPrice: Number(maxUnitPrice), quantity: Number(quantity),
        paymentMethodId: Number(paymentMethodId), seatType: seatType ? seatType as 'RESERVED' | 'STANDING' : null,
        seatGrades: [], floors: [], maxFrontNumber: null,
        adjacentOnly: seatType === 'RESERVED' && Number(quantity) >= 2 && adjacentOnly,
        deliveryMethods: [], minSellerReviewScore: null,
        expiresAt: new Date(expiresAt).toISOString(),
      })
      navigate('/agents', { replace: true, state: { notice: '자동구매를 등록했습니다.' } })
    } catch (cause) { setError(cause) } finally { setSaving(false) }
  }

  if (loading) return <LoadingState message="등록 정보를 불러오는 중이에요." />
  return <div className="grid gap-5">
    <div><h1 className="sr-only">자동구매 등록</h1><p className="mt-1 text-sm text-ink-secondary">조건에 맞는 매물이 생기면 등록한 카드로 자동 결제합니다.</p></div>
    {error !== null && <><ErrorState error={error} /><FieldErrors error={error} /></>}
    {methods.length === 0 ? <div className="rounded-md bg-surface p-5"><p className="font-bold">사용 가능한 자동결제 카드가 없습니다.</p><Button className="mt-3" onClick={() => navigate('/my/payments')}>결제수단 등록하기</Button></div> :
    <form onSubmit={submit} className="grid gap-4 rounded-md bg-surface p-5 shadow-sm">
      <label className="grid gap-1.5 text-sm font-semibold">공연<select required className={inputClass} value={performanceId} onChange={(event) => setPerformanceId(event.target.value)}><option value="">공연을 선택하세요</option>{performances.map((performance) => <option key={performance.id} value={performance.id}>{titleWithoutVenue(performance.title, performance.venueName)} · {performance.venueName}</option>)}</select></label>
      {selectedPerformance && <p className="text-xs text-ink-secondary">공연 기간 {selectedPerformance.startsOn} ~ {selectedPerformance.endsOn}</p>}
      <div className="grid grid-cols-2 gap-3"><label className="grid gap-1.5 text-sm font-semibold">장당 최대가격<input required min={1000} step={1000} type="number" className={inputClass} value={maxUnitPrice} onChange={(event) => setMaxUnitPrice(event.target.value)} /></label><label className="grid gap-1.5 text-sm font-semibold">매수<input required min={1} type="number" className={inputClass} value={quantity} onChange={(event) => setQuantity(event.target.value)} /></label></div>
      <label className="grid gap-1.5 text-sm font-semibold">자동결제 카드<select required className={inputClass} value={paymentMethodId} onChange={(event) => setPaymentMethodId(event.target.value)}><option value="">카드를 선택하세요</option>{methods.map((method) => <option key={method.id} value={method.id}>{method.alias} · {method.maskedNumber}</option>)}</select></label>
      <label className="grid gap-1.5 text-sm font-semibold">좌석 형태<select className={inputClass} value={seatType} onChange={(event) => { setSeatType(event.target.value); if (event.target.value !== 'RESERVED') setAdjacentOnly(false) }}><option value="">제한 없음</option><option value="RESERVED">지정석</option><option value="STANDING">스탠딩</option></select></label>
      {seatType === 'RESERVED' && Number(quantity) >= 2 && <label className="flex min-h-[44px] items-center gap-2 text-sm font-semibold"><input type="checkbox" checked={adjacentOnly} onChange={(event) => setAdjacentOnly(event.target.checked)} /> 연석만 매칭</label>}
      <fieldset><legend className="mb-2 text-sm font-semibold">만료 시각</legend><div className="mb-2 flex flex-wrap gap-2">{[10, 30, 60, 180].map((minutes) => <button key={minutes} type="button" className="min-h-[44px] rounded-sm border border-line px-3 text-sm font-bold" onClick={() => setExpiresAt(futureLocal(minutes))}>{minutes < 60 ? `${minutes}분` : `${minutes / 60}시간`}</button>)}</div><input aria-label="만료 시각 직접 입력" required type="datetime-local" className={`${inputClass} w-full`} value={expiresAt} min={futureLocal(1)} max={futureLocal(1440)} onChange={(event) => setExpiresAt(event.target.value)} /></fieldset>
      <p className="rounded-md bg-green-soft p-3 text-xs text-green-deep">등록 시 카드 한도를 조회하지 않으며, 실제 매칭 시점에만 결제가 승인됩니다.</p>
      <Button type="submit" disabled={saving}>{saving ? '등록 중…' : '자동구매 등록하기'}</Button>
    </form>}
  </div>
}
