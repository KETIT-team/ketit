export type OrderStatus =
  | 'PAID'
  | 'TICKET_SENT'
  | 'CONFIRMED'
  | 'DISPUTED'
  | 'REFUND_PENDING'
  | 'CANCELLED'
  | 'REFUNDED'

export type PayMode = 'AUTO_PAY' | 'NOTIFY_ONLY'

export type Ticket = {
  id: string
  title: string
  /**
   * 목업 카테고리 체계다. `CategoryTabs`는 `전체`·`콘서트`·`뮤지컬`만 그리므로 `연극`은
   * 그 탭에 걸리지 않는다 — 임박 공연 fixture처럼 마켓·검색 목록을 타지 않는 데이터에만 쓴다.
   */
  category: '콘서트' | '뮤지컬' | '연극'
  venue: string
  dateLabel: string
  dday: string
  seatGrade: string
  seatDetail: string
  quantityLabel: string
  price: number
  listPrice: number
  delivery: string
  /** 원본 detail `러닝타임` 값. `jekyll`만 원본 전사, 나머지는 창작. */
  runtime: string
  /** 원본 detail `관람등급` 값. `jekyll`만 원본 전사, 나머지는 창작. */
  ageRating: string
  /** 양도 방식 선택지. 원본 detail `양도 방식` 블록. */
  deliveryOptions: string[]
  /** 원본 detail `양도 방식` 설명 문단. */
  transferNote: string
  /** 이 매물이 걸린 회차 (`sessionBoards`의 id). */
  sessionId: string
  deliveryFee: number
  poster: string
  casting: string
  urgent: boolean
  dutch: boolean
}

export type Agent = {
  id: string
  title: string
  poster: string
  /** 희망 회차. 원본 agent-home 조건 줄 앞부분. */
  sessionLabel: string
  conditionSummary: string
  /** 좌석 형태 (+ 연석 보증). */
  seatTypeLabel: string
  /** 최소 판매자 신뢰점수. */
  reviewScore: string
  /** 자동구매 만료 조건. */
  expiry: string
  maxPrice: number
  payMode: PayMode
  status: 'ACTIVE' | 'PAUSED'
  lastSeen: string
}

/**
 * 이 주문이 어떻게 만들어졌는지. 화면이 "자동구매로 체결됐다"고 말해도 되는지는
 * 오직 이 값이 정한다 — 어느 화면도 구매 방식을 추측하지 않는다.
 * `AGENT`는 자동구매 에이전트가 자동결제한 주문, `CHECKOUT`은 직접 결제다.
 */
export type OrderOrigin = 'CHECKOUT' | 'AGENT'

export type Order = {
  id: string
  ticketId: string
  /** 공연 일시. 실제 API의 listing.sessionStartsAt과 같다. 구매 관리 탭은 이 값이 아니라 `status`로 가른다. */
  sessionStartsAt: string
  status: OrderStatus
  method: string
  amount: number
  deliveryFee: number
  paidAtLabel: string
  origin: OrderOrigin
}

/**
 * 고정 상태 어휘 → 화면 문구. 어휘 자체는 늘리지 않는다 — 매핑만 여기 둔다.
 * 원시 enum이 화면 글자로 새어나가지 않게 하는 유일한 통로다. 구매 내역(목업·실제)과 주문 채팅 요약이 같이 쓴다 —
 * 예전에는 표가 셋이라 같은 주문이 `양도 대기`·`티켓 전달을 기다리고 있어요`, `분쟁 접수됨`·`문제 확인 중`,
 * `취소됨`·`판매자 취소`로 갈렸다. 전달은 앱 전체가 쓰는 말(`티켓 전달`)이고, 주문의 `CANCELLED`는 판매자 취소뿐이다
 * (ERD `refund.cause`의 `SELLER_CANCEL`).
 */
export const orderStatusLabel: Record<OrderStatus, string> = {
  PAID: '전달 대기',
  TICKET_SENT: '전달 완료',
  CONFIRMED: '구매확정',
  DISPUTED: '분쟁 처리 중',
  REFUND_PENDING: '환불 진행 중',
  CANCELLED: '판매자 취소',
  REFUNDED: '환불 완료',
}

/** 자동구매(agent) 상태 → 화면 문구. */
export const agentStatusLabel: Record<Agent['status'], string> = {
  ACTIVE: '매칭 대기',
  PAUSED: '일시정지',
}

/** 원본 trade 화면의 `구매 방식` 줄. 하드코딩 대신 주문에서 파생한다. */
export const orderOriginLabel = (order: Order) =>
  order.origin === 'AGENT' ? '조건부 자동구매 완료' : '직접 결제 (일반 구매)'

export type UrgentItem = {
  id: string
  label: string
  value: string
  title: string
  price: number
  poster: string
  deadline: boolean
}

export type AgentDraft = {
  title: string
  /** 희망 회차 (복수 선택). 비어 있으면 전체 회차. */
  sessions: string[]
  quantityLabel: string
  seatType: string
  seatGrade: string
  requireAdjacent: boolean
  maxPrice: number
  reviewScore: string
  expiry: string
  payMode: PayMode
}

/** 프로토타입 전역 결제수단. 주문 fixture와 자동구매 검토 화면이 함께 쓴다. */
export const paymentMethodLabel = '현대카드 •••• 4921'

export const won = (value: number) => `${value.toLocaleString('ko-KR')}원`

/**
 * 할인율은 저장하지 않고 정가·판매가에서 계산한다 — 두 값과 어긋날 수 없다.
 * 소수 첫째 자리까지 (`148,000 / 160,000` → `7.5`).
 */
export const discountPct = (listPrice: number, price: number) =>
  Number((((listPrice - price) / listPrice) * 100).toFixed(1))

export const tickets: Ticket[] = [
  {
    id: 'jekyll',
    sessionId: 'jekyll-0825',
    transferNote:
      '모바일 티켓이라 결제 뒤 바로 PIN으로 전달할 수 있어요. 공연 당일 12:00까지 전달되고, D-1 같은 임박 회차에도 안전해요.',
    title: '뮤지컬 지킬앤하이드',
    category: '뮤지컬',
    venue: '샤롯데씨어터',
    dateLabel: '8/25(화) 19:30',
    dday: 'D-1',
    seatGrade: 'R석',
    seatDetail: '2층 3열',
    quantityLabel: '2매 연석',
    price: 148000,
    listPrice: 160000,
    delivery: '모바일 · PIN 전달',
    runtime: '160분 (인터미션 20분)',
    ageRating: '만 8세 이상',
    deliveryOptions: ['모바일 PIN', '현장 전달'],
    deliveryFee: 0,
    poster: '/assets/poster-jekyll.svg',
    casting: '지킬/하이드 홍광호 · 루시 선민 · 엠마 윤공주',
    urgent: true,
    dutch: false,
  },
  {
    id: 'laughs',
    sessionId: 'laughs-0902',
    transferNote:
      '지류 티켓이에요. 배송(배송비 3,000원)으로 보내고, 현장 전달을 고르면 공연장에서 직접 전달해요.',
    title: '뮤지컬 웃는 남자',
    category: '뮤지컬',
    venue: '세종문화회관 대극장',
    dateLabel: '9/2(수) 19:30',
    dday: 'D-9',
    seatGrade: 'VIP석',
    seatDetail: '1층 2열',
    quantityLabel: '1매',
    price: 178000,
    listPrice: 190000,
    delivery: '지류 · 배송',
    runtime: '165분 (인터미션 20분)',
    ageRating: '만 8세 이상',
    deliveryOptions: ['배송', '현장 전달'],
    deliveryFee: 3000,
    poster: '/assets/poster-laughs.svg',
    casting: '박효신 · 박강현',
    urgent: false,
    dutch: true,
  },
  {
    id: 'day6',
    sessionId: 'day6-0905',
    transferNote:
      '모바일 티켓이라 결제 뒤 바로 PIN으로 전달할 수 있어요. 공연 당일 12:00까지 전달돼요.',
    title: 'DAY6 2026 WORLD TOUR',
    category: '콘서트',
    venue: 'KSPO DOME',
    dateLabel: '9/5(토) 20:00',
    dday: 'D-12',
    seatGrade: '스탠딩',
    seatDetail: 'A구역 312번',
    quantityLabel: '1매',
    price: 121000,
    listPrice: 132000,
    delivery: '모바일 · PIN 전달',
    runtime: '180분 (인터미션 없음)',
    ageRating: '만 7세 이상',
    deliveryOptions: ['모바일 PIN', '현장 전달'],
    deliveryFee: 0,
    poster: '/assets/poster-day6.svg',
    casting: 'DAY6',
    urgent: false,
    dutch: false,
  },
  {
    id: 'deathnote',
    sessionId: 'deathnote-0909',
    transferNote:
      '모바일 티켓이라 결제 뒤 바로 PIN으로 전달할 수 있어요. 공연 당일 12:00까지 전달돼요.',
    title: '뮤지컬 데스노트',
    category: '뮤지컬',
    venue: '충무아트센터 대극장',
    dateLabel: '9/9(수) 19:30',
    dday: 'D-16',
    seatGrade: 'VIP석',
    seatDetail: '1층 5열',
    quantityLabel: '2매 연석',
    price: 166000,
    listPrice: 170000,
    delivery: '모바일 · PIN 전달',
    runtime: '155분 (인터미션 20분)',
    ageRating: '만 8세 이상',
    deliveryOptions: ['모바일 PIN', '현장 전달'],
    deliveryFee: 0,
    poster: '/assets/poster-deathnote.svg',
    casting: '옥주현 · 김준수',
    urgent: false,
    dutch: false,
  },
  {
    id: 'iu',
    sessionId: 'iu-0913',
    transferNote:
      '지류 티켓이에요. 배송(배송비 3,000원)으로 보내고, 현장 전달을 고르면 공연장에서 직접 전달해요.',
    title: 'IU THE GOLDEN HOUR',
    category: '콘서트',
    venue: '고척스카이돔',
    dateLabel: '9/13(일) 18:00',
    dday: 'D-20',
    seatGrade: 'R석',
    seatDetail: '1층 12열',
    quantityLabel: '2매 연석',
    price: 149000,
    listPrice: 154000,
    delivery: '지류 · 배송',
    runtime: '150분 (인터미션 없음)',
    ageRating: '만 7세 이상',
    deliveryOptions: ['배송', '현장 전달'],
    deliveryFee: 3000,
    poster: '/assets/poster-iu.svg',
    casting: '아이유',
    urgent: false,
    dutch: false,
  },
]

/** 임박 공연 달력의 같은 날짜 복수 매물 요약을 확인하기 위한 화면 전용 fixture. */
export const lastcallExtraTickets: Ticket[] = [
  {
    id: 'day6-encore',
    sessionId: 'day6-encore-0909',
    transferNote: '모바일 티켓은 PIN으로 전달돼요.',
    title: 'DAY6 2026 ENCORE',
    category: '콘서트',
    venue: 'KSPO DOME',
    dateLabel: '9/9(수) 20:00',
    dday: 'D-16',
    seatGrade: '스탠딩',
    seatDetail: 'B구역 118번',
    quantityLabel: '1매',
    price: 124000,
    listPrice: 132000,
    delivery: '모바일 · PIN 전달',
    runtime: '180분 (인터미션 없음)',
    ageRating: '만 7세 이상',
    deliveryOptions: ['모바일 PIN', '현장 전달'],
    deliveryFee: 0,
    poster: '/assets/poster-day6.svg',
    casting: 'DAY6',
    urgent: true,
    dutch: false,
  },
  {
    // 같은 공연·같은 회차에 매물이 둘이다. 임박 공연이 회차 단위로 접히는 경로를
    // 미리보기와 테스트에서 확인하려면 이런 짝이 하나는 있어야 한다.
    id: 'day6-encore-2',
    sessionId: 'day6-encore-0909',
    transferNote: '모바일 티켓은 PIN으로 전달돼요.',
    title: 'DAY6 2026 ENCORE',
    category: '콘서트',
    venue: 'KSPO DOME',
    dateLabel: '9/9(수) 20:00',
    dday: 'D-16',
    seatGrade: '스탠딩',
    seatDetail: 'A구역 42번',
    quantityLabel: '1매',
    price: 118000,
    listPrice: 132000,
    delivery: '모바일 · PIN 전달',
    runtime: '180분 (인터미션 없음)',
    ageRating: '만 7세 이상',
    deliveryOptions: ['모바일 PIN', '현장 전달'],
    deliveryFee: 0,
    poster: '/assets/poster-day6.svg',
    casting: 'DAY6',
    urgent: true,
    dutch: false,
  },
  {
    // 같은 시각(20:00)에 걸린 **다른 공연**이다. 위 DAY6가 같은 회차 매물 둘을 한 장으로
    // 접는 경로라면, 이쪽은 한 구간에 카드가 여럿이라 캐러셀이 실제로 넘어가는 경로다 —
    // 미리보기에서 그 화면을 볼 짝이 없어 매번 임시 데이터를 넣었다 빼야 했다.
    id: 'ramen-party',
    sessionId: 'ramen-party-0909',
    transferNote: '모바일 티켓은 PIN으로 전달돼요.',
    title: '연극 라면에 파송송',
    category: '연극',
    venue: '대학로 아트원씨어터 2관',
    dateLabel: '9/9(수) 20:00',
    dday: 'D-16',
    seatGrade: 'S석',
    seatDetail: '2층 1열',
    quantityLabel: '1매',
    price: 44000,
    listPrice: 50000,
    delivery: '모바일 · PIN 전달',
    runtime: '110분 (인터미션 없음)',
    ageRating: '만 13세 이상',
    deliveryOptions: ['모바일 PIN', '현장 전달'],
    deliveryFee: 0,
    poster: '/assets/poster-laughs.svg',
    casting: '박건우 · 이서진',
    urgent: true,
    dutch: false,
  },
]

export const initialAgents: Agent[] = [
  {
    id: 'agent-1',
    title: '뮤지컬 지킬앤하이드',
    poster: '/assets/poster-jekyll.svg',
    sessionLabel: '8/25, 8/27',
    conditionSummary: 'VIP/R석 · 2매 연석 · 150,000원 이하',
    seatTypeLabel: '지정석 · 연석 보증',
    reviewScore: '4.0점 이상',
    expiry: '회차 시작 3시간 전 자동 종료',
    maxPrice: 150000,
    payMode: 'AUTO_PAY',
    // 이 공연은 이미 `order-1`로 결제가 끝났다. 같은 회차를 계속 감시하는 자동구매는
    // 사실과 어긋나므로 멈춘 상태로 둔다 — `/my/purchases`가 같은 공연을 두 줄로
    // 보여주던 원인이기도 하다.
    status: 'PAUSED',
    lastSeen: '2시간 전',
  },
  {
    id: 'agent-2',
    title: 'DAY6 2026 WORLD TOUR',
    poster: '/assets/poster-day6.svg',
    sessionLabel: '9/5(토) 회차',
    conditionSummary: '스탠딩 · 1매 · 130,000원 이하',
    seatTypeLabel: '스탠딩',
    reviewScore: '무관',
    expiry: '회차 당일 자동 종료',
    maxPrice: 130000,
    payMode: 'NOTIFY_ONLY',
    // 아직 구하지 못한 공연이라 이쪽이 감시 중이다.
    status: 'ACTIVE',
    lastSeen: '방금 전',
  },
]

export const initialOrders: Order[] = [
  {
    id: 'order-1',
    ticketId: 'jekyll',
    sessionStartsAt: '2027-08-25T19:30:00+09:00',
    status: 'PAID',
    method: paymentMethodLabel,
    amount: 148000,
    deliveryFee: 0,
    paidAtLabel: '방금',
    // 이 fixture 주문에는 자동구매 연결이 없다. 직접 결제로 둔다.
    origin: 'CHECKOUT',
  },
]

export const urgentItems: UrgentItem[] = [
  {
    id: 'jekyll',
    label: '양도 마감',
    value: '8/25 12:00',
    title: '지킬앤하이드',
    price: 148000,
    poster: '/assets/poster-jekyll.svg',
    deadline: true,
  },
  {
    id: 'laughs',
    label: '다음 인하까지',
    value: '00:42:16',
    title: '웃는 남자',
    price: 174000,
    poster: '/assets/poster-laughs.svg',
    deadline: false,
  },
]

/**
 * 티켓 id -> 마감/인하 시각. 마켓 카드의 배지가 이 값을 쓴다.
 * 별도 `마감임박` 섹션이 있었으나 아래 매물 목록과 이름이 겹쳐 카드로 흡수했다.
 */
export const urgentById: Record<string, UrgentItem> = Object.fromEntries(
  urgentItems.map((item) => [item.id, item]),
)

export function searchTickets(all: Ticket[], q: string): Ticket[] {
  const needle = q.trim().toLowerCase()
  if (!needle) return all
  return all.filter((t) => t.title.toLowerCase().includes(needle))
}

/** 시드 카드와 같은 짧은 회차 표기: `8/25(화) 19:30` → `8/25`. */
export const shortSessionLabel = (sessions: string[]) =>
  sessions.length ? sessions.map((s) => s.split('(')[0]).join(', ') : '전체 회차'

/** 공연명으로 포스터를 찾고, 모르는 공연은 기본 포스터로 떨어진다. */
export const posterForTitle = (title: string) =>
  tickets.find((t) => t.title === title)?.poster ?? '/assets/poster-jekyll.svg'

export function agentFromDraft(draft: AgentDraft, seq: number): Agent {
  return {
    id: `agent-${seq}`,
    title: draft.title,
    poster: posterForTitle(draft.title),
    // 시드 카드(`initialAgents[0]`)와 같은 짧은 표기로 맞춘다:
    // `8/25(화) 19:30` → `8/25`, `VIP석 / R석` → `VIP/R석`, `2매` → `2매 연석`.
    sessionLabel: shortSessionLabel(draft.sessions),
    conditionSummary: `${draft.seatGrade.replace(/석 \/ /g, '/')} · ${draft.quantityLabel}${
      draft.requireAdjacent ? ' 연석' : ''
    } · ${won(draft.maxPrice)} 이하`,
    seatTypeLabel: draft.requireAdjacent ? `${draft.seatType} · 연석 보증` : draft.seatType,
    reviewScore: draft.reviewScore,
    expiry: draft.expiry,
    maxPrice: draft.maxPrice,
    payMode: draft.payMode,
    status: 'ACTIVE',
    lastSeen: '방금 전',
  }
}

/* ── Phase 2 fixtures (ported from getit.html @ bbe9b00) ───────────────── */

export type Session = {
  id: string
  /** 원본 `.round .day` — 날짜 + 요일 */
  dayLabel: string
  timeLabel: string
  /** 원본 `.dday` 배지. 기준일은 8/24 (jekyll 8/25 회차가 D-1). */
  dday: string
  /** `최저 14.8만` 또는 `매물 없음` */
  lowestLabel: string
  soldOut: boolean
}

/**
 * 원본 detail `.showtime` 표기 — `8/25(화) 19:30`. 회차 픽커의 `8/25 화`을
 * 그대로 쓰지 않고 원본 형식으로 되돌린다.
 */
export const sessionShowtime = (session: Session) =>
  `${session.dayLabel.replace(/ (\S+)$/, '($1)')} ${session.timeLabel}`

export type SessionBoard = {
  /** 원본 회차 선택 헤더 우측 문구 */
  note: string
  sessions: Session[]
}

/** 티켓별 회차 목록. `jekyll`은 원본 detail 화면 값 그대로. */
export const sessionBoards: Record<string, SessionBoard> = {
  jekyll: {
    note: '8월 · 매물 14건',
    sessions: [
      { id: 'jekyll-0824', dayLabel: '8/24 월', timeLabel: '14:00', lowestLabel: '최저 15.2만', dday: 'D-DAY', soldOut: false },
      { id: 'jekyll-0825', dayLabel: '8/25 화', timeLabel: '19:30', lowestLabel: '최저 14.8만', dday: 'D-1', soldOut: false },
      { id: 'jekyll-0827', dayLabel: '8/27 목', timeLabel: '19:30', lowestLabel: '최저 15.5만', dday: 'D-3', soldOut: false },
      { id: 'jekyll-0828', dayLabel: '8/28 금', timeLabel: '14:00', lowestLabel: '매물 없음', dday: 'D-4', soldOut: true },
      { id: 'jekyll-0829', dayLabel: '8/29 토', timeLabel: '19:30', lowestLabel: '최저 16.0만', dday: 'D-5', soldOut: false },
    ],
  },
  laughs: {
    note: '9월 · 매물 6건',
    sessions: [
      { id: 'laughs-0902', dayLabel: '9/2 수', timeLabel: '19:30', lowestLabel: '최저 17.4만', dday: 'D-9', soldOut: false },
      { id: 'laughs-0904', dayLabel: '9/4 금', timeLabel: '19:30', lowestLabel: '최저 17.8만', dday: 'D-11', soldOut: false },
      { id: 'laughs-0906', dayLabel: '9/6 일', timeLabel: '14:00', lowestLabel: '매물 없음', dday: 'D-13', soldOut: true },
    ],
  },
  day6: {
    note: '9월 · 매물 9건',
    sessions: [
      { id: 'day6-0905', dayLabel: '9/5 토', timeLabel: '20:00', lowestLabel: '최저 12.1만', dday: 'D-12', soldOut: false },
      { id: 'day6-0906', dayLabel: '9/6 일', timeLabel: '18:00', lowestLabel: '최저 12.6만', dday: 'D-13', soldOut: false },
      { id: 'day6-0907', dayLabel: '9/7 월', timeLabel: '18:00', lowestLabel: '매물 없음', dday: 'D-14', soldOut: true },
    ],
  },
  deathnote: {
    note: '9월 · 매물 5건',
    sessions: [
      { id: 'deathnote-0909', dayLabel: '9/9 수', timeLabel: '19:30', lowestLabel: '최저 16.6만', dday: 'D-16', soldOut: false },
      { id: 'deathnote-0911', dayLabel: '9/11 금', timeLabel: '19:30', lowestLabel: '최저 16.9만', dday: 'D-18', soldOut: false },
    ],
  },
  iu: {
    note: '9월 · 매물 7건',
    sessions: [
      { id: 'iu-0913', dayLabel: '9/13 일', timeLabel: '18:00', lowestLabel: '최저 14.9만', dday: 'D-20', soldOut: false },
      { id: 'iu-0914', dayLabel: '9/14 월', timeLabel: '17:00', lowestLabel: '최저 15.3만', dday: 'D-21', soldOut: false },
    ],
  },
}

export type Seller = {
  name: string
  /** 아바타에 쓰는 이니셜 */
  initials: string
  reviewScore: number
  tradeCount: number
  verified: boolean
  /** 원본 판매자 카드 보조 문구 */
  summary: string
}

/** 티켓별 판매자. `jekyll`은 원본 detail 판매자 카드 값 그대로. */
export const sellersByTicket: Record<string, Seller> = {
  jekyll: {
    name: '제이엠',
    initials: 'JM',
    reviewScore: 4.8,
    tradeCount: 14,
    verified: true,
    summary: '휴대전화 본인인증 완료 · 누적 판매 14건 · 판매자 취소 0회',
  },
  laughs: {
    name: '하니',
    initials: 'HN',
    reviewScore: 4.6,
    tradeCount: 9,
    verified: true,
    summary: '휴대전화 본인인증 완료 · 누적 판매 9건 · 판매자 취소 0회',
  },
  day6: {
    name: '데이식스팬',
    initials: 'D6',
    reviewScore: 4.9,
    tradeCount: 22,
    verified: true,
    summary: '휴대전화 본인인증 완료 · 누적 판매 22건 · 판매자 취소 0회',
  },
  deathnote: {
    name: '노트',
    initials: 'NT',
    reviewScore: 4.4,
    tradeCount: 6,
    verified: true,
    summary: '휴대전화 본인인증 완료 · 누적 판매 6건 · 판매자 취소 1회',
  },
  iu: {
    name: '유애나',
    initials: 'UA',
    reviewScore: 4.7,
    tradeCount: 11,
    verified: true,
    summary: '휴대전화 본인인증 완료 · 누적 판매 11건 · 판매자 취소 0회',
  },
}

export type TransferEvent = {
  id: string
  title: string
  description: string
  /** fixture 문자열. Date/타이머를 쓰지 않는다. */
  timeLabel: string
  done: boolean
  /** 일어나지 않은 채 지나간 단계 (`대기`가 아니라 `해당 없음`). */
  skipped: boolean
}

/**
 * 두 타임라인(양도 진행 · 주문 상태 흐름)이 같은 주문에서 서로 다른 이야기를
 * 하지 않도록, 단계 진행 여부를 여기 한 곳에서만 판정한다.
 *
 * 구매확정은 판매자의 `TICKET_SENT` 기록 뒤에만 가능하다. 따라서 `CONFIRMED`는
 * 티켓 전달 단계를 거친 상태이며, 전달 단계를 건너뛴 주문은 만들지 않는다.
 */
export function orderProgress(order: Order) {
  const ticketSent = order.status === 'TICKET_SENT' || order.status === 'CONFIRMED'
  const confirmed = order.status === 'CONFIRMED'
  return { confirmed, ticketSent, ticketSentSkipped: false }
}

/** 원본 `trade` 화면의 양도 진행 타임라인. 1단계는 주문 값을 그대로 쓴다. */
export function transferEvents(order: Order): TransferEvent[] {
  const { confirmed, ticketSent, ticketSentSkipped } = orderProgress(order)
  return [
    {
      id: 'paid',
      title: '안전결제 완료',
      // 구매자가 실제로 결제한 금액은 상품금액 + 배송비다 (ESCROW-AMT-001).
      // 히어로 요약과 이 줄이 갈라지지 않도록 한 곳에서 같은 식을 쓴다.
      description: `${order.method} · ${won(order.amount + order.deliveryFee)}`,
      timeLabel: order.paidAtLabel,
      done: true,
      skipped: false,
    },
    {
      id: 'requested',
      title: '판매자에게 양도 요청 전달',
      description: '판매자가 양도 준비 중이에요.',
      timeLabel: order.paidAtLabel,
      done: true,
      skipped: false,
    },
    {
      id: 'waiting',
      title: '양도 대기',
      description: ticketSent
        ? '판매자가 예매처 양도 링크를 보냈어요.'
        : ticketSentSkipped
          ? '판매자 양도 기록 없이 구매확정해서 이 단계는 지나갔어요.'
          : '예매처 양도 링크가 등록되면 알려드릴게요.',
      timeLabel: ticketSent ? '완료' : ticketSentSkipped ? '해당 없음' : '대기',
      done: ticketSent,
      skipped: ticketSentSkipped,
    },
    {
      id: 'confirmed',
      title: '양도 확인 · 구매확정',
      description: confirmed
        ? '구매자가 구매를 확정했어요.'
        : '예매처에서 내 예매 내역을 확인한 뒤 구매를 확정해요.',
      timeLabel: confirmed ? '완료' : '대기',
      done: confirmed,
      skipped: false,
    },
  ]
}

export type EscrowStep = {
  title: string
  body: string
  state: string
  done: boolean
  skipped: boolean
}

/**
 * 원본 `escrow` 화면의 주문 상태 흐름. `transferEvents`와 같은 `orderProgress`를
 * 쓰므로 2단계(티켓 전달)와 양도 타임라인의 `양도 대기`는 항상 같은 상태다.
 */
export function escrowSteps(order: Order): EscrowStep[] {
  const { confirmed, ticketSent, ticketSentSkipped } = orderProgress(order)
  return [
    {
      title: '1. 결제 완료',
      body: '등록된 카드로 안전결제가 승인되었어요.',
      state: '완료',
      done: true,
      skipped: false,
    },
    {
      title: '2. 티켓 전달',
      body: ticketSentSkipped
        ? '판매자 전달 기록 없이 구매확정돼서 이 단계는 기록되지 않았어요.'
        : '판매자가 모바일 티켓 링크를 구매자에게 전송해요.',
      state: ticketSent ? '완료' : ticketSentSkipped ? '해당 없음' : '대기',
      done: ticketSent,
      skipped: ticketSentSkipped,
    },
    {
      title: '3. KETIT 대금 보관 (에스크로)',
      body: '입장 거부 등 현장 확인을 위해 공연 시점까지 대금을 보호해요.',
      state: confirmed ? '보관 해제' : '보관 중',
      done: confirmed,
      skipped: false,
    },
    {
      title: '4. 구매확정 → 판매자 정산',
      body: '구매확정 시 판매자 정산계좌로 대금이 100% 입금돼요.',
      state: confirmed ? '정산 완료' : '대기',
      done: confirmed,
      skipped: false,
    },
  ]
}

/** 원본 `agent-form-create`의 칩 텍스트. */
export const agentFormOptions = {
  sessions: ['8/25(화) 19:30', '8/27(목) 19:30', '8/29(토) 19:30', '8/30(일) 14:00'],
  quantities: ['1매', '2매', '3매', '4매'],
  seatTypes: ['지정석', '스탠딩'],
  seatGrades: ['VIP석 / R석', 'S석 이상', '전체 등급'],
  reviewScores: ['무관', '3.5점 이상', '4.0점 이상', '4.5점 이상'],
  expiries: ['회차 시작 3시간 전 자동 종료', '회차 당일 자동 종료', '직접 종료할 때까지 유지'],
}

/* ── Phase 0b fixtures (ported from getit-before.html @ bbe9b00) ─────────
 * 웨이브 A(채팅) · B(MY) · C(판매·자동인하) · D(결제·분쟁·매칭·검색)가 쓰는
 * fixture만 모았다. 화면·컴포넌트는 각 웨이브가 만든다.
 * 값은 원본 화면 전사이며, 원본이 자기모순이거나 값을 주지 않는 곳만 창작이다
 * (보고서 "invented" 항목 참고).
 */

/* ── 웨이브 A — 채팅 (원본 chat-list 4165 · chat-room 4212) ───────────── */

export type PriceOfferStatus =
  | 'PENDING'
  | 'ACCEPTED'
  | 'PAID'
  | 'REJECTED'
  | 'WITHDRAWN'
  | 'EXPIRED'

export type ChatThread = {
  id: string
  /** 이 대화가 걸린 매물. `tickets`의 id. */
  ticketId: string
  peerName: string
  /** 아바타 이니셜 */
  peerInitials: string
  peerTrustScore: number
  /** 목록 줄 제목 — 원본 `제이엠 · 지킬앤하이드` */
  listTitle: string
  preview: string
  /** fixture 문자열. Date/타이머를 쓰지 않는다. */
  timeLabel: string
  unread: number
}

export const chatThreads: ChatThread[] = [
  {
    id: 'thread-jekyll',
    ticketId: 'jekyll',
    peerName: '제이엠',
    peerInitials: 'JM',
    peerTrustScore: 4.8,
    listTitle: '제이엠 · 지킬앤하이드',
    preview: '네, 공연 당일 12시 전에 양도 링크 보내드릴게요.',
    timeLabel: '5분 전',
    unread: 1,
  },
  {
    id: 'thread-day6',
    ticketId: 'day6',
    peerName: '데이식스팬',
    peerInitials: 'D6',
    peerTrustScore: 4.9,
    listTitle: '데이식스팬 · DAY6 콘서트',
    preview: '안전결제로 진행해 주시면 바로 양도 처리할게요.',
    timeLabel: '1시간 전',
    unread: 0,
  },
  {
    id: 'thread-iu',
    ticketId: 'iu',
    peerName: '골든아워',
    peerInitials: 'IU',
    peerTrustScore: 4.7,
    listTitle: '골든아워 · IU 콘서트',
    preview: '양도 완료했어요. 예매처에서 확인 부탁드려요!',
    timeLabel: '어제',
    unread: 0,
  },
]

/**
 * 가격제안. 프로토타입은 생성·수락만 만들고 나머지 상태는 표시용이다.
 * 할인율은 저장하지 않는다 — `discountPct(ticket.listPrice, pricePerTicket)`.
 */
export type PriceOffer = {
  id: string
  threadId: string
  ticketId: string
  /** 1매당 제안가 */
  pricePerTicket: number
  status: PriceOfferStatus
  /** 수락 시 단독 예약 잔여 표기. fixture 문자열. */
  reserveLabel: string
  /** 수락 시 매물이 잠기는 시간 */
  reserveWindowLabel: string
}

export const priceOffers: PriceOffer[] = [
  {
    id: 'OF-84920',
    threadId: 'thread-jekyll',
    ticketId: 'jekyll',
    pricePerTicket: 140000,
    status: 'ACCEPTED',
    reserveLabel: '09:58 남음',
    reserveWindowLabel: '10분',
  },
  {
    id: 'OF-84771',
    threadId: 'thread-day6',
    ticketId: 'day6',
    pricePerTicket: 115000,
    status: 'PENDING',
    reserveLabel: '수락 대기 중',
    reserveWindowLabel: '10분',
  },
  {
    id: 'OF-84512',
    threadId: 'thread-iu',
    ticketId: 'iu',
    pricePerTicket: 132000,
    status: 'EXPIRED',
    reserveLabel: '기한 만료',
    reserveWindowLabel: '10분',
  },
]

export type ChatMessage = {
  id: string
  threadId: string
  from: 'me' | 'peer'
  /** `offer`·`offerAccepted`는 본문 대신 `offerId`의 카드를 그린다. */
  kind: 'text' | 'offer' | 'offerAccepted'
  text: string
  offerId?: string
}

/** 원본 chat-room 말풍선 순서 그대로. `bubble bot` = peer, `bubble user` = me. */
export const chatMessages: ChatMessage[] = [
  {
    id: 'msg-1',
    threadId: 'thread-jekyll',
    from: 'peer',
    kind: 'text',
    text: '안녕하세요! 지킬앤하이드 8/25(화) 19:30 R석 2층 3열 2매 연석 양도합니다.',
  },
  {
    id: 'msg-2',
    threadId: 'thread-jekyll',
    from: 'me',
    kind: 'text',
    text: '안녕하세요! 공연이 내일인데 양도 가능한 시간이 어떻게 되나요?',
  },
  {
    id: 'msg-3',
    threadId: 'thread-jekyll',
    from: 'peer',
    kind: 'text',
    text: '공연 당일 12시까지 모바일 PIN으로 보내드려요. 결제가 확인되면 바로 보내드립니다.',
  },
  {
    id: 'msg-4',
    threadId: 'thread-jekyll',
    from: 'me',
    kind: 'offer',
    text: '⚡ 가격제안을 보냈어요',
    offerId: 'OF-84920',
  },
  {
    id: 'msg-5',
    threadId: 'thread-jekyll',
    from: 'peer',
    kind: 'offerAccepted',
    text: '🎉 가격제안이 수락되었습니다!',
    offerId: 'OF-84920',
  },
  {
    id: 'msg-6',
    threadId: 'thread-jekyll',
    from: 'me',
    kind: 'text',
    text: '감사합니다! 지금 바로 제안가로 결제할게요.',
  },
  {
    id: 'msg-7',
    threadId: 'thread-day6',
    from: 'peer',
    kind: 'text',
    text: '안전결제로 진행해 주시면 바로 양도 처리할게요.',
  },
  {
    id: 'msg-8',
    threadId: 'thread-iu',
    from: 'peer',
    kind: 'text',
    text: '양도 완료했어요. 예매처에서 확인 부탁드려요!',
  },
]

/** 원본 `agent-chat` — 대화로 자동구매 조건을 만드는 흐름의 스크립트. */
export type AgentChatTurn = {
  id: string
  from: 'me' | 'bot'
  text: string
  /** 봇 턴이 제시하는 빠른 선택 칩 */
  chips?: string[]
}

export const agentChatScript: AgentChatTurn[] = [
  {
    id: 'ac-1',
    from: 'bot',
    text: '어떤 공연 티켓을 찾으세요? 공연명과 회차, 좌석 조건을 편하게 말해주세요.',
  },
  {
    id: 'ac-2',
    from: 'me',
    text: '지킬앤하이드 8월 회차 찾고 있어. 15만원 아래였으면 좋겠고 R석 이상 2매 연석이면 좋겠어. 모바일 PIN이면 돼.',
  },
  {
    id: 'ac-3',
    from: 'bot',
    text: '좋아요. 지금까지는 지킬앤하이드 / 8월 회차 / R석 이상 / 2매 연석 / 15만원 이하 / 모바일 PIN으로 이해했어요. 판매자는 양도 이력이 있는 사람만 볼까요?',
    chips: ['양도 5회 이상', '본인인증 필수', '상관없어요'],
  },
  {
    id: 'ac-4',
    from: 'me',
    text: '본인인증은 되어 있어야 하고 양도 5회 이상이면 좋겠어.',
  },
  {
    id: 'ac-5',
    from: 'bot',
    text: '조건을 정리했어요. 다음 화면에서 상한가와 자동 안전결제 여부를 최종 확인할게요.',
  },
]

/** 원본 `agent-chat-new` 첫 화면. */
export const agentChatIntro = {
  greeting: '안녕하세요! KETIT 티켓 맞춤 자동구매 서비스입니다. 🎫',
  body: '어떤 티켓을 찾으시나요? 공연명, 원하는 회차, 좌석 등급, 희망 상한가를 편하게 말씀해 주세요! 조건에 부합하는 티켓이 등록되면 즉시 자동 매칭해 드려요.',
  suggestions: ['지킬앤하이드 15만 원 이하', '데스노트 17만 원 이하', 'DAY6 콘서트 13만 원 이하'],
  placeholder: '원하는 공연과 회차, 상한가를 입력해보세요',
  composePlaceholder: '메시지를 입력하세요...',
  /** 조건 정리를 마쳤을 때의 CTA (원본 `agent-chat`). */
  confirmLabel: '정리된 조건 확인하기',
}

/* ── 웨이브 B — MY (원본 seller-auction 5195 외) ──────────────────────── */

export type SellerAccountStatus = 'ACTIVE' | 'TEMPORARILY_SUSPENDED' | 'PERMANENTLY_SUSPENDED'

export type UserProfile = {
  id: string
  name: string
  initials: string
  email: string
  reviewScore: number
  encoreVibeScore: number
  pointBalance: number
  verifiedLabel: string
  /** 마스킹된 인증 번호. 원문 저장 금지. */
  phoneMasked: string
  sellerStatus: SellerAccountStatus
  sellerStatusLabel: string
  sellerCancelLabel: string
  level: string
  levelTitle: string
  levelStats: string
  /** KETIT 페이 보관 자산 */
  payBalance: number
  payAccountLabel: string
}

export const userProfile: UserProfile = {
  id: 'me',
  name: '제이엠',
  initials: 'JM',
  email: 'jeim@ketit.com',
  reviewScore: 4.8,
  encoreVibeScore: 78,
  pointBalance: 10000,
  verifiedLabel: '휴대전화 본인인증 완료',
  phoneMasked: '010-••••-4821',
  sellerStatus: 'ACTIVE',
  sellerStatusLabel: '정상 (ACTIVE)',
  sellerCancelLabel: '0건 (0%)',
  level: 'KETIT Lv.42',
  levelTitle: '클린 거래자 (상위 2% 매너)',
  levelStats: '분쟁 0건 · 양도 확인율 100% · 정가 초과 등록 0건',
  payBalance: 383000,
  payAccountLabel: '국민은행 4821',
}

/**
 * 관심 티켓·최근 본 티켓의 공통 줄. 가격은 저장하지 않는다 —
 * `reverseListingId`가 있으면 그 자동인하의 `currentPrice`, 없으면 `ticket.price`.
 */
export type TicketRef = {
  id: string
  ticketId: string
  badge: string
  reverseListingId?: string
}

/** 최근 본 목록이 찜/미찜을 함께 보이도록 `deathnote`·`iu`는 일부러 빠져 있다. */
export const wishlist: TicketRef[] = [
  { id: 'wish-laughs', ticketId: 'laughs', badge: '자동인하 중', reverseListingId: 'rv-laughs' },
  { id: 'wish-day6', ticketId: 'day6', badge: '안전결제' },
  { id: 'wish-jekyll', ticketId: 'jekyll', badge: '직접 수령' },
]

export const recentlyViewed: TicketRef[] = [
  { id: 'recent-laughs', ticketId: 'laughs', badge: '자동인하 중', reverseListingId: 'rv-laughs' },
  { id: 'recent-day6', ticketId: 'day6', badge: 'KETIT 페이' },
  { id: 'recent-deathnote', ticketId: 'deathnote', badge: 'KETIT 페이' },
  { id: 'recent-iu', ticketId: 'iu', badge: 'KETIT 페이' },
]

export type Review = {
  id: string
  author: string
  timeLabel: string
  body: string
  /** 관람 공연 — `tickets`의 title */
  performance: string
}

/** 원본은 12건이라고 쓰고 2건만 보여준다. 총 건수는 `reviewCount`. */
export const reviewCount = 12

export const reviews: Review[] = [
  {
    id: 'review-1',
    author: '민수 님',
    timeLabel: '3일 전',
    body: '"자동인하로 정가보다 싸게 잘 구했습니다! 공연장 앞에서 직접 수령했는데 좌석도 설명 그대로였어요."',
    performance: '뮤지컬 웃는 남자',
  },
  {
    id: 'review-2',
    author: '카메라조아 님',
    timeLabel: '1주일 전',
    body: '"자동구매로 순식간에 거래 체결해주셔서 감사합니다. 양도 링크 바로 보내드렸어요!"',
    performance: 'DAY6 2026 WORLD TOUR',
  },
]


/** 카드 원문·CVC는 어디에도 두지 않는다. 마스킹 표기만. */
export type PaymentMethod = {
  id: string
  /** 주문·자동구매 화면이 쓰는 짧은 표기 */
  label: string
  brand: string
  editionLabel: string
  maskedNumber: string
  holder: string
  expires: string
  primary: boolean
}

export const paymentMethods: PaymentMethod[] = [
  {
    id: 'pm-hyundai',
    label: paymentMethodLabel,
    brand: 'SSAFY CARD',
    editionLabel: 'ZERO Edition',
    maskedNumber: '•••• •••• •••• 4921',
    holder: 'KIM SSAFY',
    expires: '08/29',
    primary: true,
  },
  {
    id: 'pm-shinhan',
    label: '신한카드 •••• 8820',
    brand: 'Shinhan Card',
    editionLabel: 'KETIT PAY',
    maskedNumber: '•••• •••• •••• 8820',
    holder: 'KIM SSAFY',
    expires: '11/28',
    primary: false,
  },
]

/** 판매 대금 정산 전용 계좌. 구매 환불은 원 결제의 카드 취소로 처리한다. */
export const settlementAccount = {
  bank: 'KB국민은행',
  bankInitials: 'KB',
  maskedNumber: '•••••••• 4821',
  holder: '김싸피',
  verifiedLabel: '인증 완료',
  /** 판매 등록 화면의 짧은 표기 */
  shortLabel: '국민은행 •••• 4821',
}

export type FaqEntry = {
  id: string
  question: string
  answer: string
}

export const faqEntries: FaqEntry[] = [
  {
    id: 'faq-reverse',
    question: 'Q. 자동인하 최저가 도달 후 유지는 어떻게 되나요?',
    answer:
      '최저가에 도달하면 더 내려가지 않고 그 가격으로 공연 시작까지 유지돼요. 공연이 시작되면 매물이 자동으로 내려갑니다.',
  },
  {
    id: 'faq-refund',
    question: 'Q. KETIT 페이 에스크로 안전결제 환불 정책이 궁금해요.',
    answer:
      '구매확정 전에는 대금을 KETIT이 보관해요. 환불이 확정되면 구매자의 계좌 연결 없이 원 결제를 토스페이먼츠에서 전액 카드 취소합니다.',
  },
  {
    id: 'faq-agent',
    question: 'Q. 티켓 자동구매 조건 매칭 및 자동 결제 기준은 무엇인가요?',
    answer:
      '공연·회차·좌석 등급·매수·상한가·판매자 리뷰 평점을 모두 충족하는 매물이 등록되는 첫 시점에 선착순으로 결제를 시도해요. 자동 안전결제를 끄면 결제 전에 알림으로 먼저 확인합니다.',
  },
]

export const supportCenter = {
  title: '거래 문제 신고 내역',
  description: '거래 중 접수한 문제 신고와 처리 결과를 확인하세요.',
  ctaLabel: '분쟁 심사 내역 보기',
}

/* ── 웨이브 C — 판매·자동인하 (원본 sell-create 4653 · reverse-* 4864) ──── */

export type ListingStatus =
  | 'AVAILABLE'
  | 'RESERVED'
  | 'PAYMENT_PENDING'
  | 'SUSPENDED_BY_POLICY'
  | 'SOLD'

/**
 * 자동인하 매물. **가격은 고정 fixture 값이다** — 하락 틱을 시뮬레이션하지 않고
 * `currentPrice`/`nextPrice`/`nextDropLabel`을 그대로 표시한다.
 */
export type ReverseListing = {
  id: string
  ticketId: string
  /** `sessionBoards`의 회차 id */
  sessionId: string
  status: ListingStatus
  /** 시작가 = 정가 */
  startPrice: number
  currentPrice: number
  nextPrice: number
  floorPrice: number
  stepAmount: number
  stepIntervalLabel: string
  /** 다음 자동인하까지. fixture 문자열. */
  nextDropLabel: string
  endLabel: string
}

export const reverseListings: ReverseListing[] = [
  {
    // 검색 화면 더치 카드(`sr-jekyll-2`)의 실제 매물. 가격은 그 카드와 같은 값이다.
    id: 'rv-jekyll',
    ticketId: 'jekyll',
    sessionId: 'jekyll-0824',
    status: 'AVAILABLE',
    startPrice: 160000,
    currentPrice: 152000,
    nextPrice: 150000,
    floorPrice: 140000,
    stepAmount: 2000,
    stepIntervalLabel: '30분',
    nextDropLabel: '00:18:40',
    endLabel: '공연 시작 시각',
  },
  {
    id: 'rv-laughs',
    ticketId: 'laughs',
    sessionId: 'laughs-0902',
    status: 'AVAILABLE',
    startPrice: 190000,
    currentPrice: 178000,
    nextPrice: 174000,
    floorPrice: 140000,
    stepAmount: 4000,
    stepIntervalLabel: '1시간',
    nextDropLabel: '00:42:16',
    endLabel: '공연 시작 시각',
  },
  {
    id: 'rv-deathnote',
    ticketId: 'deathnote',
    sessionId: 'deathnote-0909',
    status: 'AVAILABLE',
    startPrice: 170000,
    currentPrice: 168000,
    nextPrice: 164000,
    floorPrice: 140000,
    stepAmount: 4000,
    stepIntervalLabel: '1시간',
    nextDropLabel: '01:12:40',
    endLabel: '공연 시작 시각',
  },
]

/** 내 판매 매물 (원본 `sales-history`). 더치는 `reverseListingId`가 가격을 갖는다. */
export type SellerListing = {
  id: string
  ticketId: string
  kind: 'NORMAL' | 'DUTCH'
  status: ListingStatus
  /** 실제 GET /api/listings/mine 응답의 deletedAt. 값이 있으면 숨긴 매물이다. */
  deletedAt?: string | null
  badge: string
  subLabel: string
  /**
   * 일반 판매 1매당 단가. 정가를 넘을 수 없다. 더치 매물은 가격을 갖지 않는다 —
   * `reverseListingId`가 정본이다. 배송비는 판매자 입력이 아니다 (ESCROW-AMT-002).
   */
  pricePerTicket?: number
  /** 등록 폼이 받은 좌석 세부 (등급·층·구역·열·좌석번호). */
  seatDetail?: string
  reverseListingId?: string
}

export const sellerListings: SellerListing[] = [
  {
    id: 'sl-laughs',
    ticketId: 'laughs',
    kind: 'DUTCH',
    status: 'AVAILABLE',
    badge: '자동인하 중',
    subLabel: '공연까지 9일',
    reverseListingId: 'rv-laughs',
  },
  {
    id: 'sl-deathnote',
    ticketId: 'deathnote',
    kind: 'DUTCH',
    status: 'AVAILABLE',
    badge: '자동인하 중',
    subLabel: '공연까지 16일',
    reverseListingId: 'rv-deathnote',
  },
  {
    id: 'sl-iu',
    ticketId: 'iu',
    kind: 'NORMAL',
    status: 'AVAILABLE',
    badge: '판매 중',
    subLabel: '9/13(일) 18:00 · D-20',
    pricePerTicket: 149000,
    seatDetail: 'R석 1층 12열 21번, 22번 · 연석 보증',
  },
]

/**
 * 자동구매 (원본 `reverse-setup` · `reverse-agent`). 자동인하 1건만 단독 감시한다.
 * 상태 어휘는 자동구매(agent)와 같다.
 */
export type TargetReservation = {
  id: string
  reverseListingId: string
  targetPrice: number
  payMode: PayMode
  status: 'ACTIVE' | 'PAYMENT_PENDING' | 'DONE' | 'CANCELLED' | 'EXPIRED'
  quantityLabel: string
  deliveryFee: number
  platformFee: number
  /** 최대 총 결제금액 = targetPrice + deliveryFee + platformFee */
  maxTotal: number
  methodLabel: string
  checklist: string[]
}

export const targetReservations: TargetReservation[] = [
  {
    id: 'target-1',
    reverseListingId: 'rv-laughs',
    targetPrice: 158000,
    payMode: 'AUTO_PAY',
    status: 'ACTIVE',
    quantityLabel: '1매',
    deliveryFee: 3000,
    platformFee: 0,
    maxTotal: 161000,
    methodLabel: paymentMethodLabel,
    checklist: [
      '티켓 판매 중 · 정가 이하',
      '판매자 본인인증 · ★ 4.8 확인',
      'KETIT 에스크로 안전결제 적용',
      `${paymentMethodLabel} 결제 준비 완료`,
      '목표 가격 158,000원 이하 대기 중',
    ],
  },
]

/** 원본 `reverse-setup`의 목표가 도달 시 선택지. */
export const targetPayModeOptions: { id: PayMode; title: string; description: string }[] = [
  {
    id: 'NOTIFY_ONLY',
    title: '결제 전에 나에게 확인',
    description: '조건을 충족하면 알림을 보내고 승인 후 결제해요.',
  },
  {
    id: 'AUTO_PAY',
    title: '자동 안전결제',
    description: '미리 승인한 한도 안에서 바로 안전결제를 시도해요.',
  },
]

/** 원본 `reverse-detail`의 예약 권한 범위 문구. */
export const targetScopeNotes = [
  '이 티켓 1건만 단독 매칭',
  '구매 성공 시 자동구매 자동 종료',
  '다른 티켓에는 결제 권한을 사용하지 않음',
]

/** 원본 `sell-create`의 선택지. 배송비는 플랫폼 표준값이며 판매자가 정하지 않는다. */
export const sellFormOptions = {
  saleTypes: [
    {
      id: 'NORMAL' as const,
      title: '일반 판매',
      description: '고정 가격으로 판매하며, 가격제안을 허용할 수 있어요.',
    },
    {
      id: 'DUTCH' as const,
      title: '자동인하 (자동인하)',
      description: '시작가부터 최저가까지 설정한 주기마다 자동인하돼요.',
    },
  ],
  quantities: ['1매', '2매', '3매', '4매'],
  seatTypes: ['지정석 (좌석 번호)', '스탠딩 (입장 번호)'],
  seatGrades: ['VIP석', 'R석', 'S석', 'A석'],
  /** 양도 / 배송 방식 (1개 이상 선택). 배송비는 고정. */
  deliveryMethods: [
    { id: 'pin', label: 'PIN / 모바일 전달', fee: 0 },
    { id: 'meet', label: '현장 수령', fee: 0 },
    { id: 'post', label: '배송 / 등기', fee: 3000 },
    { id: 'etc', label: '기타 방식', fee: 0 },
  ],
  dropAmounts: ['2,000원씩', '4,000원씩', '6,000원씩', '10,000원씩'],
  dropIntervals: ['30분마다', '1시간마다', '3시간마다', '6시간마다'],
}

/** 원본 `sell-create` 자동인하 폼의 초기값 (웃는 남자 VIP석 기준). */
export const sellDutchDefaults = {
  listPrice: 190000,
  startPrice: 190000,
  floorPrice: 140000,
  stepAmount: 4000,
  stepIntervalLabel: '1시간마다',
  startAtLabel: '등록 즉시 (2026-08-27 12:00)',
  simulationLabel: '190,000원(정가) ➔ 최저 140,000원 (총 13회 인하)',
  platformFeeLabel: '0원 (수수료 0% 무료)',
}

/* ── 웨이브 D — 결제·분쟁·매칭·검색 ─────────────────────────────────── */

/** 원본 `dispute` 5146의 고정 사유. 확장은 화면이 아니라 여기서 한다. */
export type DisputeReason = { id: string; label: string }

export const disputeReasons: DisputeReason[] = [
  { id: 'fake-adjacent', label: '허위 연석 (지정석 연석 보증 불일치)' },
  { id: 'mismatch', label: '티켓 정보 불일치 또는 위조 티켓' },
  { id: 'entry-denied', label: '현장에서 입장 불가 / 무효 티켓' },
  { id: 'not-delivered', label: '기한 내 티켓 미전달' },
  { id: 'etc', label: '기타 분쟁 사유' },
]

export const disputeCopy = {
  banner: '에스크로 정산이 즉시 보류돼요',
  bannerBody:
    '신고 접수 즉시 주문 상태가 DISPUTED로 전환되며, 판매자 정산 및 24시간 자동 구매확정이 중단되고 관리자가 증빙을 검토합니다.',
  reasonLegend: '신고 사유를 선택해주세요 (필수)',
  detailLegend: '상세 내용 설명 (필수)',
  evidenceLegend: '증빙 첨부 (사진 3장 · 장당 5MB, 동영상 1개 · 30초 20MB)',
  evidenceMax: 3,
  evidenceImageMb: 5,
  evidenceVideoMb: 20,
  processTitle: '관리자 분쟁 조정 절차',
  processBody:
    '구매자 제출 증빙 및 거래 채팅 내역을 기반으로 사실 확인 후, 구매자 승소 시 결제대금 전액 환불 및 판매자 제재 조치가 진행됩니다.',
  submitLabel: '이 사유로 문제 신고 접수하기',
}

/** 원본 `search` 4016의 챗봇 변환 필터 칩 (SRCH-BOT-009). */
export const searchFilterChips: {
  id: string
  label: string
  defaultOn: boolean
  /** 회차 칩이 거르는 `sessionBoards` 회차 id. */
  sessionId?: string
}[] = [
  { id: 'sort-price', label: '낮은가격순 정렬', defaultOn: true },
  { id: 'session', label: '8/25(화) 19:30 (4)', defaultOn: true, sessionId: 'jekyll-0825' },
  { id: 'seat', label: '지정석 R석 (3)', defaultOn: true },
  { id: 'adjacent', label: '2매 연석 보증 (2)', defaultOn: true },
  { id: 'mobile', label: '모바일 PIN (5)', defaultOn: false },
]

export const searchCopy = {
  defaultQuery: '뮤지컬 지킬앤하이드 R석 2연석',
  placeholder: '공연명으로 검색',
  sortLabel: '✓ 낮은가격순 (정가 대비 할인순)',
}

/** 원본 `search` 결과 카드. 같은 공연의 서로 다른 매물이라 티켓과 1:1이 아니다. */
export type SearchResult = {
  id: string
  ticketId: string
  /** `sessionBoards`의 회차 id — 회차 칩이 이걸로 거른다. */
  sessionId: string
  /** 더치 매물이면 그 자동인하 매물. 카드가 여기로 간다. */
  reverseListingId?: string
  castingLabel: string
  seatLabel: string
  price: number
  dutch: boolean
  /** 하단 보조 줄 */
  noteLabel: string
  adjacentGuaranteed: boolean
}

export const searchResults: SearchResult[] = [
  {
    id: 'sr-jekyll-1',
    ticketId: 'jekyll',
    sessionId: 'jekyll-0825',
    castingLabel: '홍광호 · 선민 · 윤공주',
    seatLabel: 'R석 2층 3열',
    price: 148000,
    dutch: false,
    noteLabel: '모바일 · 가격제안 가능',
    adjacentGuaranteed: true,
  },
  {
    id: 'sr-jekyll-2',
    ticketId: 'jekyll',
    sessionId: 'jekyll-0824',
    reverseListingId: 'rv-jekyll',
    castingLabel: '신성록 · 아이비',
    seatLabel: 'R석 1층 7열',
    price: 152000,
    dutch: true,
    noteLabel: '자동인하 · 30분마다 2,000원↓',
    adjacentGuaranteed: true,
  },
]

/** 원본 `payment` 3944. 배송비는 티켓, 결제수단은 `paymentMethods`에서 온다. */
export const checkoutCopy = {
  platformFee: 0,
  platformFeeLabel: '0원 (무료)',
  installmentLabel: '💳 일시불 (수수료 0원)',
  recurringLabel: '✓ 정기결제 1회 승인',
  escrowTitle: 'KETIT 안전결제 (에스크로 보호)',
  escrowBody:
    '결제 즉시 판매자에게 돈이 송금되지 않으며, 티켓 전달 확인 후 공연 시작 24시간 뒤에 정산됩니다.',
  capNote: '개정 공연법에 따라 결제 총액이 정가를 초과하는 거래는 원천 차단됩니다.',
  changeMethodLabel: '카드 변경',
}

/**
 * 원본 `agent-match` 4554. `AUTO_PAY`는 결제 완료, `NOTIFY_ONLY`는 결제 링크 제시 —
 * 결과가 갈리는 근거는 `agent.payMode`이므로 여기 다시 쓰지 않는다.
 */
export type AgentMatch = {
  id: string
  agentId: string
  ticketId: string
  sessionId: string
  pricePerTicket: number
  quantityLabel: string
  seatLabel: string
  deliveryLabel: string
  /** 자동결제 진행 문구 */
  progressLabel: string
}

export const agentMatches: AgentMatch[] = [
  {
    id: 'match-1',
    agentId: 'agent-1',
    ticketId: 'jekyll',
    sessionId: 'jekyll-0825',
    pricePerTicket: 148000,
    quantityLabel: '2매 연석 보증',
    seatLabel: 'R석 2층 3열 · 2매 연석 보증',
    deliveryLabel: '모바일 PIN',
    progressLabel: `${paymentMethodLabel}로 결제 처리 중`,
  },
  {
    id: 'match-2',
    agentId: 'agent-2',
    ticketId: 'day6',
    sessionId: 'day6-0905',
    pricePerTicket: 121000,
    quantityLabel: '1매',
    seatLabel: '스탠딩 A구역 312번 · 1매',
    deliveryLabel: '모바일 PIN',
    progressLabel: '알림전용이라 결제는 승인 후에 진행돼요.',
  },
]

export const agentMatchCopy = {
  title: '설정한 조건을 100% 충족하는 티켓이 매칭되었어요',
  body: '공연·회차·지정석 연석·가격·판매자 신뢰 조건을 모두 만족하며, 선착순 자동결제가 승인되었습니다.',
  autoPayCta: '자동결제 완료 내역 보기',
  notifyOnlyCta: '지금 결제하러 가기',
}
