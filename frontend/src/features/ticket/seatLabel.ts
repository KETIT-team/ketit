import type { Listing } from '../../api/types'
import { floorLabel } from '../common/floorLabel'
import { zoneLabel } from '../common/zoneLabel'

type SeatFields = Pick<Listing, 'seatType' | 'seatGrade' | 'floor' | 'zone' | 'rowNo' | 'seatNumbers' | 'entryNo'>

/**
 * 매물 한 건의 좌석을 한 줄로 적는다 — 지정석은 `R석 1층 F14구역 8열 11번`, 스탠딩은 `스탠딩 · 입장번호 12, 13`.
 *
 * <p>상세(`ApiTicketDetailPage`)와 결제(`ApiCheckoutPage`)가 같은 줄을 보여야 한다. 사용자는 상세에서
 * 본 좌석이 결제 화면의 그 좌석인지를 글자로 대조한다. 구역은 `zoneLabel`로 단위를 붙인다.
 */
export function seatLabel(listing: SeatFields): string {
  if (listing.seatType === 'STANDING') return `${listing.seatGrade} · 입장번호 ${listing.entryNo?.join(', ') ?? '-'}`
  return [
    listing.seatGrade,
    listing.floor ? floorLabel(listing.floor) : '',
    zoneLabel(listing.zone),
    listing.rowNo ? `${listing.rowNo}열` : '',
    listing.seatNumbers?.length ? `${listing.seatNumbers.join(', ')}번` : '',
  ].filter(Boolean).join(' ')
}
