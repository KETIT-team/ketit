import { useEffect, useState } from 'react'
import { priceOffersApi, type PriceOffer } from '../../api/priceOffers'

/**
 * 예약 중인 매물이 내 가격제안 때문에 예약된 것인지. 매물 응답은 누구에게 예약됐는지 말하지 않으므로
 * 내 제안 목록(`role=BUYER&listingId=`)에서 결제 시한이 남은 `ACCEPTED`를 찾는다 — 결제 화면과 같은 조회다.
 * 예약 중이 아니거나 비로그인이면 부르지 않는다. 조회가 실패하면 없는 것으로 본다(예전 화면 그대로다).
 */
export function useAcceptedOffer(token: string | null, listingId: number | null, reserved: boolean): PriceOffer | null {
  const [found, setFound] = useState<{ key: string; offer: PriceOffer | null } | null>(null)
  const key = token && listingId !== null && reserved ? `${token}:${listingId}` : null
  useEffect(() => {
    if (!key || !token || listingId === null) return
    let live = true
    priceOffersApi.list(token, { role: 'BUYER', listingId, status: 'ACCEPTED' })
      .then(page => {
        const now = Date.now()
        const offer = page.items.find(item => item.listingId === listingId && item.status === 'ACCEPTED'
          && !!item.expiresAt && Date.parse(item.expiresAt) > now) ?? null
        if (live) setFound({ key, offer })
      })
      .catch(() => { if (live) setFound({ key, offer: null }) })
    return () => { live = false }
  }, [key, token, listingId])
  return found && found.key === key ? found.offer : null
}
