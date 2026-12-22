# KETIT 프론트엔드

티켓 중고거래 서비스의 웹 앱이다. React 19 + Vite + react-router + Tailwind v4. 배포본은 실제 백엔드 API로 빌드한다. 저장소 공통 규칙은 루트 `CLAUDE.md`를 따른다.

## 명령어

```bash
cd frontend
npm run dev                          # 개발 서버. .env.example을 .env.local로 복사해 설정한다
npm run test                         # 전체 테스트(vitest, jsdom)
npm run test -- src/features/agents  # 일부만
npm run lint                         # oxlint
npm run build                        # 타입 검사와 빌드
```

테스트는 소스 옆에 `*.test.ts(x)`로 둔다. 페이지를 추가하면 테스트도 만든다.

## 구조

| 경로 | 맡는 것 |
|---|---|
| `src/AppShell/` | 헤더, 백바, 하단 탭, 우하단 버튼, 라우트별 크롬 |
| `src/pages/` | 라우트 하나에 페이지 하나 |
| `src/features/` | 기능별 컴포넌트와 규칙 |
| `src/api/` | 백엔드 클라이언트와 조회 훅 |
| `src/auth/` | `AuthProvider`, 로그인이 필요한 라우트를 감싸는 `RequireAuth` |
| `src/payments/` | 토스 위젯과 결제 시도 대조 |
| `src/data/` | 목업 데이터와 전역 스토어 |
| `src/config/runtime.ts` | 목업/실제 API 스위치 |
| `src/test/setup.ts` | 모든 테스트의 공통 준비 |
| `public/sw.js` | 웹 푸시 서비스워커 |

**화면을 추가하는 순서:** `src/routeComponents.ts`와 `src/routeComponentsForTests.ts`에 등록하고, `App.tsx`에 라우트를, `src/AppShell/AppShell.tsx`의 `chromeByRoute`에 한 줄을 넣는다.

**본문 폭과 보이는 제목은 크롬이 그린다.** 페이지에는 `max-w-*`를 두지 않고 `h1`은 `sr-only`로 둔다. 보이게 두면 제목이 두 번 나온다.

### 기능별 지침

그 폴더나 화면을 고치기 전에 읽는다.

| 다루는 것 | 지침 |
|---|---|
| 진입점, 백바, 하단 탭, 본문 폭, 시트 화면, 이탈 확인 | `src/AppShell/README.md` |
| 공용 컴포넌트를 쓰는 법 | `src/features/common/README.md` |
| 모바일: safe-area, 키보드, 터치 영역, 모달 뒤로가기, 스크롤 복원, 포스터 | `src/features/common/MOBILE_UI.md` |
| 파일 첨부 | `src/features/common/FileAttachment.md` |
| 홈, 순위, 임박 공연, 공연 상세, 찜·최근 본 | `src/features/market/README.md` |
| 자동인하 카드, `/dutch`, 매물 상세의 인하 표시 | `src/features/home-dutch/README.md` |
| 검색, 챗봇 | `src/features/search/README.md` |
| 자동구매 등록과 목록 | `src/features/agents/README.md` |
| 판매 등록·수정, 공연 구역 관리 | `src/features/sell/README.md` |
| 구매 관리, 목록 부품 | `src/features/my/README.md` |
| 가격제안 | `src/features/offers/README.md` |
| 결제, 환불 문구 | `src/payments/README.md` |
| 주문 채팅 | `src/features/chat/README.md` |
| 기기 알림, 서비스워커 | `src/features/notifications/README.md` |
| 프로필 / 리뷰 / 포인트 | `src/features/profile/README.md`, `src/features/reviews/README.md`, `src/features/points/README.md` |
| 관리자 분쟁 / 대금 확인 | `src/features/admin-disputes/README.md`, `src/features/admin-review/README.md` |
| 시안과 디자인 자료 | `design/README.md` |

## 제품 결정

- **어느 화면이 주 기능이고 어디로 들어가는지는 제품 결정이다. 바꾸려면 먼저 묻는다.** 지금 값은 `src/AppShell/README.md`의 진입점 표에 있다.
- **화면 문구에는 실제로 동작하는 기능만 적는다.** 요구사항은 문구에도 적용된다(예: `PERF-PRICE-006`에 따라 정가를 사전 검증하지 않으므로, 검증한다고 쓰지 않는다).

## API

- **목업과 실제 호출은 `VITE_USE_MOCK_API` 하나로 가른다.** `false`일 때만 실제 API를 부르고, 테스트는 항상 목업이다. 계약은 `docs/api/`를 따르고 클라이언트는 `src/api/`에 둔다.
- **목업에 근거가 없는 화면은 실제 API에서만 연다**(`/ranking`, `/dutch`, `/recent`, `/search/chat`, `/payments/:paymentId`). 예시 데이터만 있는 화면은 목업에서만 연다(`/reverse/*`, `/agents/*/chat`, `/agents/:agentId/match`, `/design/admin-disputes`). 배포본에 예시 데이터가 보이면 안 된다.
- **결과를 모르는 생성 요청은 같은 본문과 같은 멱등키로 다시 보낸다**(`api/client.ts`의 `mutationKey`). 새 키로 보내면 결제나 매물이 두 건 생긴다. 4xx를 받으면 키를 버린다. 거절도 키에 묶여 재생되기 때문이다. `IDEMPOTENCY_REQUEST_IN_PROGRESS`만 같은 키로 다시 보낸다.

## 로딩과 오류

- **로딩 화면은 데이터를 한 번도 받지 못했을 때만 그린다.** 다시 불러오는 동안에는 보이던 목록을 둔다. 지웠다 그리면 카드가 접히고 스크롤이 튄다. 뒤에서 도는 재조회가 실패해도 목록을 둔다. 예외는 가격이 시각에 매인 홈 자동인하 구획이다.
- 첫 로딩의 뼈대는 실제 목록과 같은 배치로 그린다.
- 다음 페이지가 실패하면 받은 목록을 두고 그 끝에 `다시 시도`를 둔다.
- 건수는 끝까지 받았을 때만 적는다. 받은 만큼 적으면 전체로 읽힌다.
- **입력 오류는 그 칸 옆에 그리고 첫 오류로 스크롤과 포커스를 옮긴다.** 제출 버튼이 맨 아래라, 위에만 그리면 아무 반응이 없는 것처럼 보인다.

## 새로 만들기 전에 찾을 것

| 필요한 것 | 쓰는 것 |
|---|---|
| 버튼, 입력, 모달·바텀시트 | `common/Button`(링크는 `buttonClass`), `common/TextField`, `common/Modal` |
| 로딩, 오류, 서버 필드 오류 | `common/AsyncState`, `common/Skeleton` |
| 짧은 선택 / 긴 선택 / 시트로 고르기 | `common/ChoiceChips` / `common/OptionPicker` / `common/PickerField` |
| 날짜와 시각 표기, 글자 수 | `common/datetime`, `common/CharCounter` |
| 전달 방법, 층, 구역 표기 | `common/deliveryLabels`, `common/floorLabel`, `common/zoneLabel` |
| 포스터, 가로 넘기기, 짧은 알림 | `common/PosterImage`, `common/Carousel`, `common/Toast` |
| 빈 목록, 탭, 상태 배지, 하트 | `my/ui`의 `EmptyNote`, `TabBar`, `StatusPill`, `HeartButton` |
| 검색창, 매물 카드, 공연 카드 | `market/SearchField`, `market/ApiListingCard`, `market/PerformanceCard` |
| 회원 사진, 별점 | `profile/Avatar`, `reviews/Stars` |
| 아이콘 | `AppShell/icons.tsx` |

**날짜와 선택 칸은 위 컴포넌트로 만든다.** `<select>`와 `type="date"`는 기기마다 다른 화면을 띄운다.

## 화면의 말

| 쓰는 말 | 뜻 | 쓰지 않는 말 |
|---|---|---|
| 자동구매 | 조건에 맞는 매물을 자동으로 결제(`AP-*`) | 예약구매, 목표가 예약 |
| 자동인하 | 시간이 지나면 가격이 내려가는 매물(`DUTCH`) | 역경매, 더치옥션 |
| 임박 공연 | `/lastcall` | 라스트콜, 마감 임박 |
| 티켓 검색 | `/search`. 제출 버튼만 `검색` | 공연 검색, 매물 검색 |
| 모바일 PIN, 현장 전달, 직접 협의 | 전달 방법. 배송은 제공하지 않는다 | 공식 양도, 실물 배송 |

- 코드의 enum, 라우트, 요구사항 ID는 원래 이름을 쓴다. **화면에는 상태를 한국어 이름으로 바꿔 보인다.** 바꾸는 표는 한 곳에만 둔다.
- **화면의 금액은 실제로 청구되는 금액이다.** 한 결제의 금액은 한 곳에서 계산해 모든 자리에 같은 값을 보인다. 예상 금액은 예상이라고 적는다.
- 진행 단계의 완료 표시는 실제로 일어난 일에만 붙인다.
- `전체보기`는 다른 화면으로 가는 링크에만 쓴다. 보기 전환은 `달력 보기`처럼 결과를 적는다.
- 공연장과 함께 그리는 공연 제목은 `market/performanceTitle`을 거친다. API와 검색에는 원래 제목을 쓴다.
- 글이 있어야 이해되는 화면은 컨트롤을 고친다. 설명문은 지우면 사용자가 무엇을 잘못하는지 답할 수 있을 때만 넣고, 이미 표에 있는 값은 다시 쓰지 않는다.

## 디자인

- 화면의 기준은 `design/prototype_04_lastcall.html`, 색·반경·글꼴 값의 정본은 `src/index.css`의 `@theme`이다.
- **모바일 웹이 기준이다.** 393px에서 확인하고 360px까지 지원한다. 배치가 갈리면 모바일을 따른다.
- 기본 행동은 검정(`primary`), 강조 행동은 초록(`accent`)이다. 버튼 색은 `common/Button`의 `variant`로만 고른다.
- 글자와 배경의 대비는 4.5:1 이상으로 둔다. 보조 글자는 `ink-secondary`나 `muted`, 초록 글자는 `green-deep`을 쓴다. 주황은 배경과 테두리에 쓰고 그 위의 글자는 `ink`로 둔다.
- 가격, 남은 시간, 건수처럼 변하는 숫자에는 `tabular-nums`를 준다. 없으면 숫자가 바뀔 때 줄이 흔들린다.
- 카드 안을 나눌 때는 구분선(`line-subtle`)을 쓴다. 카드 안에 카드를 넣지 않는다.
- 홈 구획 제목은 `text-[26px]`, 그 밖의 섹션 제목은 `text-base`이고 둘 다 `font-extrabold`다. 홈·순위·임박 공연 카드는 제목 13px, 가격 19px, 보조 11.5px를 함께 쓴다. 가격이 카드에서 가장 크다.
- **전역 CSS는 `index.css`의 `@layer base` 안에 둔다.** 밖에 두면 모든 Tailwind 유틸리티를 이겨 컴포넌트가 덮어쓸 수 없다.
- daisyUI는 `index.css`의 `include`에 적은 부품만 켠다. 전부 켜면 쓰지 않는 CSS까지 배포된다.
- **`truncate`를 쓰는 카드는 감싸는 그리드·플렉스마다 `min-w-0`을 준다.** 한 겹만 빠져도 문서가 화면보다 넓어진다.
- **가로 스크롤 안에 `sr-only`나 `absolute`를 넣으면 바로 위 요소에 `relative`를 준다.** 없으면 문서 폭이 늘어나 하단 탭이 화면 밖으로 밀린다.
- 절취선(`market/TicketTear`)은 노치 지름이 16px이다. 카드 간격이 그보다 좁은 목록에 쓰면 이웃 카드의 노치와 붙는다.
