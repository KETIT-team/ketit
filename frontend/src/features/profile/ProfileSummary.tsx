import type { ReactNode } from 'react'
import type { PublicProfile } from '../../api/profiles'
import type { SellerStatus } from '../../api/types'
import { cardClass } from '../my/ui'
import Avatar from './Avatar'
import { StarRating } from '../reviews/Stars'
import { sellerStatusLabels } from './sellerStatus'

const sellerStatusTones: Record<SellerStatus, string> = { ACTIVE: 'bg-green-soft text-green-deep', TEMPORARILY_SUSPENDED: 'bg-orange-soft text-ink', PERMANENTLY_SUSPENDED: 'bg-red-50 text-red-800' }
/** SellerReviews와 같은 형식 — 평균은 소수 한 자리로 맞춘다. */
const scoreFormat = new Intl.NumberFormat('ko-KR', { minimumFractionDigits: 1, maximumFractionDigits: 1 })

/**
 * 공개 프로필 맨 위 카드. 닉네임·판매 상태와 두 숫자(평점·판매자 취소)를 한 번씩만 보여 준다.
 * 리뷰 개수는 리뷰 목록 응답에만 있어(`GET /api/users/{id}/reviews`) 바로 아래 리뷰 제목이 맡는다.
 */
export default function ProfileSummary({ profile }: { profile: PublicProfile }) {
  return <section className={`${cardClass} grid gap-4`} aria-label="판매자 공개 정보">
    <div className="flex items-center gap-3"><Avatar nickname={profile.nickname} imageUrl={profile.profileImageUrl} />
      <div className="grid min-w-0 justify-items-start gap-1"><h2 className="min-w-0 break-all text-xl font-extrabold">{profile.nickname}</h2>
        <span className={`rounded-pill px-2 py-0.5 text-xs font-semibold ${sellerStatusTones[profile.sellerStatus] ?? 'bg-soft text-ink-secondary'}`}>{sellerStatusLabels[profile.sellerStatus] ?? '상태 확인 필요'}</span></div>
    </div>
    <dl className="grid grid-cols-2 divide-x divide-line rounded-md bg-soft py-3 text-center">
      <Stat label="평점" value={profile.reviewScore === null ? '–' : scoreFormat.format(profile.reviewScore)} note={profile.reviewScore === null ? '아직 없어요' : <StarRating score={profile.reviewScore} />} />
      <Stat label="판매자 취소" value={`${profile.sellerCancelledOrderCount}건`} />
    </dl>
  </section>
}

function Stat({ label, value, note }: { label: string; value: string; note?: ReactNode }) {
  return <div className="grid min-w-0 content-start gap-0.5 px-1"><dt className="text-[11.5px] text-ink-secondary">{label}</dt><dd className="text-[19px] font-extrabold">{value}</dd>{note && <dd className="break-keep text-[11.5px] text-muted">{note}</dd>}</div>
}
