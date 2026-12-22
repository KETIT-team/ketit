import { useEffect, useState } from 'react'
import { useNavigate, useParams } from 'react-router'
import { ApiError, type Listing } from '../api'
import { useAuth } from '../auth/AuthProvider'
import Button from '../features/common/Button'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import ListingEditor from '../features/sell/ListingEditor'
import { listingWorkspace } from '../features/sell/workspace'
import type { SellerEligibility } from '../features/sell/listingWorkspace'

/**
 * 저장한 뒤 갈 곳과 그곳에서 띄울 말.
 *
 * <p>등록·수정 응답은 매칭과 카드 승인까지 끝난 상태를 싣는다(`listing-api.md` §3 부수 효과 4). 기다리던
 * 자동구매가 그 자리에서 사 가면 `SOLD`로 오는데, 그 매물은 `판매 중`이 아니라 `판매 내역`에 있다.
 * 이미 팔린 매물의 설명만 고친 경우도 `SOLD`지만 이번에 팔린 것이 아니므로 `수정했어요`라고 한다.
 */
function afterSave(saved: Listing, original?: Listing): [string, { replace: true; state: { notice: string } }] {
  const sold = saved.status === 'SOLD'
  const notice = sold && original?.status !== 'SOLD' ? `${original ? '수정' : '등록'}하자마자 자동구매로 팔렸어요.`
    : original ? '매물을 수정했어요.' : '판매 중 목록에 올렸어요.'
  return [sold ? '/my/listings?view=sold' : '/my/listings', { replace: true, state: { notice } }]
}

export default function ApiSellCreatePage() {
  const { listingId } = useParams()
  const { token } = useAuth()
  const navigate = useNavigate()
  const [retry, setRetry] = useState(0)
  const [data, setData] = useState<{ eligibility: SellerEligibility; original?: Listing } | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [loading, setLoading] = useState(true)
  useEffect(() => {
    let active = true
    // A route/token change invalidates the previously authorized resource.
    // eslint-disable-next-line react/set-state-in-effect
    setLoading(true); setError(null); setData(null)
    const load = async () => {
      if (!token) throw new ApiError(401, 'UNAUTHENTICATED', '로그인이 필요합니다.')
      if (listingId && (!/^\d+$/.test(listingId) || !Number.isSafeInteger(Number(listingId)) || Number(listingId) < 1)) throw new ApiError(404, 'LISTING_NOT_FOUND', '매물을 찾을 수 없습니다.')
      const [eligibility, original] = await Promise.all([listingWorkspace.eligibility(token), listingId ? listingWorkspace.get(Number(listingId)) : undefined])
      if (original && original.sellerId !== eligibility.userId) throw new ApiError(403, 'FORBIDDEN', '본인 매물만 수정할 수 있습니다.')
      if (active) setData({ eligibility, original })
    }
    load().catch((cause) => { if (active) setError(cause) }).finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [listingId, token, retry])
  // 시트가 화면을 전부 덮으므로 이 래퍼도 늘어나야 한다 — 안 그러면 폼의 고정 버튼바가
  // 화면 바닥이 아니라 내용 끝에 멈춘다.
  return <div className="flex min-w-0 flex-1 flex-col gap-5">
    {/* 제목은 시트가 그린다(`Modal`의 `tall` → `h1`). 여기 또 두면 스크린리더가 같은 말을
        두 번 읽고 `h2 → h1` 순서가 되어 계층이 뒤집힌다. */}
    {loading ? <LoadingState message="판매자 정보를 확인하고 있어요." /> : error ? <ErrorState error={error} action={<Button onClick={() => setRetry((value) => value + 1)}>다시 불러오기</Button>} /> : data && token &&
      <ListingEditor key={`${listingId ?? 'new'}-${retry}`} api={listingWorkspace} token={token} eligibility={data.eligibility} original={data.original}
        onReload={() => setRetry((value) => value + 1)} onSaved={(saved) => navigate(...afterSave(saved, data.original))} />}
  </div>
}
