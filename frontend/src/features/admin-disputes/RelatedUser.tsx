import { useEffect, useState } from 'react'
import type { UserProfile } from '../../api'
import { LoadingState } from '../common/AsyncState'
import type { AdminDisputeApi } from './api'
import { AdminError } from './shared'
import { StarRating } from '../reviews/Stars'
import { sellerStatusLabels } from '../profile/sellerStatus'
import { recordAt } from '../common/datetime'

export default function RelatedUser({ api, token, id, title }: { api: AdminDisputeApi; token: string; id: number; title: string }) {
  const [data, setData] = useState<UserProfile | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [attempt, retry] = useState(0)
  useEffect(() => {
    let active = true
    api.user(token, id).then(value => { if (active) setData(value) }).catch(e => { if (active) setError(e) })
    return () => { active = false }
  }, [api, token, id, attempt])
  return <section className="min-w-0 rounded-lg border border-line bg-surface p-4" aria-label={title}>
    <p className="text-xs font-semibold text-brand-green">{title}</p>
    <h3 className="mt-1 font-bold">회원 {id}</h3>
    {error ? <AdminError error={error} retry={() => { setError(null); retry(n => n + 1) }} /> : !data ? <LoadingState /> : <>
      <strong className="mt-3 block text-lg">{data.nickname}</strong>
      <dl className="mt-3 grid grid-cols-2 gap-x-3 gap-y-2 break-all text-sm">
        <div><dt className="text-xs text-ink-secondary">판매 상태</dt><dd>{sellerStatusLabels[data.sellerStatus] ?? data.sellerStatus}</dd></div>
        <div><dt className="text-xs text-ink-secondary">평점</dt><dd>{data.reviewScore === null ? '리뷰 없음' : <span className="inline-flex items-center gap-1"><StarRating score={data.reviewScore} size="h-3.5 w-3.5" />{data.reviewScore}</span>}</dd></div>
        <div><dt className="text-xs text-ink-secondary">취소 누적</dt><dd>{data.sellerCancelledOrderCount}건</dd></div>
        <div><dt className="text-xs text-ink-secondary">판매 정지</dt><dd>{data.sellSuspendedUntil ? `${recordAt(data.sellSuspendedUntil)}까지` : data.sellerStatus === 'PERMANENTLY_SUSPENDED' ? '기한 없음' : '없음'}</dd></div>
      </dl>
    </>}
  </section>
}
