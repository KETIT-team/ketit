import { useId, type ReactNode } from 'react'
import { Link } from 'react-router'
import Carousel from '../common/Carousel'

/**
 * 홈의 가로 구획 하나. 제목 줄과 트랙만 소유하고 카드는 받는다.
 *
 * 트랙을 직접 짜지 않는다 — `Carousel`이 Embla로 드래그·스냅·끝 감지·데스크톱 화살표를
 * 이미 준다. 가로로 넘겨 보는 목록의 정본은 그쪽이다.
 *
 * 선반 카드에는 절취선(`TicketTear`)을 넣지 않는다. `Carousel`의 트랙 간격은 `gap-2`(8px)인데
 * `frontend/CLAUDE.md`는 노치 지름 16px보다 넓은 카드 간격을 요구한다 — 간격을 그만큼 올리지 않는 한
 * 절취선 카드는 이웃 노치와 붙어 모래시계로 보인다.
 */
export default function HomeShelf({ title, to, label, subheader, body, children }: {
  title: string
  to?: string
  label: string
  /** 제목과 트랙 사이. 장르 탭처럼 선반의 내용을 고르는 컨트롤이 여기 온다. */
  subheader?: ReactNode
  /**
   * 트랙 자리를 통째로 대신한다 — 로딩·오류·빈 상태를 넘기는 자리다. 넘기면 `Carousel`을
   * 그리지 않는다. `null`은 그 자리를 비우라는 뜻이며 `undefined`(안 넘김)와 구분한다.
   *
   * 제목과 `subheader`는 이 값과 무관하게 항상 남는다. 상태에 따라 제목·탭까지 사라지면
   * 장르를 고른 사람이 다른 장르로 돌아갈 길을 잃는다(S15P21B105-200 최종 리뷰 C1).
   */
  body?: ReactNode
  children?: ReactNode
}) {
  const headingId = useId()
  // `min-w-0`이 필요하다. 선반 안에는 `truncate`·`line-clamp` 카드가 들어가는데 플렉스
  // 아이템의 기본 `min-width: auto`가 그 줄의 전체 길이를 조상까지 밀어 올려, 체인 중간
  // 한 곳만 빠져도 문서가 화면보다 넓어진다(`frontend/CLAUDE.md`). `HomeDutchSection`이
  // 자기 `<section>`에 들고 있던 것을 여기로 올린 것이며, 네 구획이 함께 가져간다.
  return (
    <section aria-labelledby={headingId} className="flex min-w-0 flex-col gap-3">
      <div className="flex items-center justify-between gap-3">
        <h2 id={headingId} className="text-[26px] font-extrabold leading-tight tracking-[-0.05em] text-ink [text-wrap:balance]">{title}</h2>
        {to && <Link to={to} className="-mr-2 inline-flex min-h-11 shrink-0 items-center px-2 text-sm font-semibold text-ink-secondary">전체보기</Link>}
      </div>
      {subheader}
      {body !== undefined ? body : <Carousel label={label}>{children}</Carousel>}
    </section>
  )
}
