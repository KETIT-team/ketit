# 홈 자동인하 티켓 (#93)

## 실제 API 연결

`MarketPage`는 검색어와 카테고리가 없는 홈에서 `HomeDutchSection`을 조립한다. API 모드에서는 `GET /api/home/dutch-listings`를 query 없이 호출하고, 로그인 상태면 토큰을 싣는다 — 서버가 본인이 올린 매물을 뺀다(`LIST-HOME-003`). 로그아웃 상태는 토큰 없이 부른다. mock 모드에서는 `createPreviewLoader`만 사용한다. preview 데이터가 production 오류의 fallback으로 사용되는 경로는 없다.

응답 정본은 `docs/api/listing-api.md`의 `GET /api/home/dutch-listings`와 `LIST-DUTCH-008`이다. `frontend/src/api/homeDutch.ts`가 `{ items, pricedAt }`와 카드 필드를 검증한다. `DUTCH`·`AVAILABLE` 선별과 정렬은 서버 책임이며 FE가 검색 첫 페이지를 거르거나 가격을 계산하지 않는다.

## 가격과 시간

- 서버가 준 `currentUnitPrice`, `discountRate`, `dutch.floorPrice`, `dutch.nextUnitPrice`, `dutch.nextDropAt`을 그대로 표시한다.
- 응답을 받은 시점의 `Date.now()`와 `pricedAt` 차이를 clock offset으로 저장한다. countdown은 `Date.now() + offset`과 `nextDropAt`의 차이다.
- 0초가 되면 같은 목록 endpoint를 다시 호출하며, 서버의 새 응답 전체가 도착한 뒤에만 가격을 교체한다.
- 0초·창 포커스·탭 복귀의 재조회 동안에는 보이던 카드를 그대로 두고, 새 응답이 오면 통째로 바꾼다. 빈 목록을 받은 뒤의 재조회도 구획을 다시 세우지 않는다.
- 재조회 실패 시 가격을 자체 변경하지 않고 오류와 수동 재시도를 제공한다. 실패한 스냅샷의 카드는 내린다 — 다음 인하 시각이 지난 가격을 살아 있는 값처럼 두지 않기 위해서다. 그래서 `다시 시도`는 첫 로드처럼 로딩 문구를 거친다.
- pending 요청을 합치고 component unmount 시 fetch와 interval을 정리한다.
- `nextUnitPrice`와 `nextDropAt`이 모두 `null`이면 최저가 도달 상태로 표시하고 countdown하지 않는다.
- **카드(`DutchCard`)는 한 모양이고 세로로 쌓는다.** 왼쪽 썸네일, 오른쪽에 공연명 / 좌석 / 현재가·할인 배지·정가 / `다음 174,000원 · 00:09:58`이다. 할인율은 가격 옆에 둔다. 포스터 위에서는 포스터 색에 따라 읽히지 않는다.
- 상태가 바뀌어도 그 줄은 사라지지 않는다(`최저가` 배지·`가격 확인 중`이 같은 자리에 들어간다). 줄이 생겼다 없어지면 1초마다 카드 높이가 흔들린다.
- **구매자 화면에는 최저가 금액과 최저가까지의 진행 막대를 그리지 않는다.** 바닥이 보이면 기다릴 이유가 되어 자동인하가 성립하지 않는다. 판매 관리는 본인 매물이라 최저가를 보인다.
- 목록이 비면(로딩도 오류도 아닌데 `items.length === 0`) 구획 전체를 그리지 않는다. 로딩과 오류는 그대로 보인다. 홈 구획의 공통 규칙은 `../market/README.md`에 있다.

## 매물 상세

- 티켓 상세(`ApiTicketDetailPage`)도 같은 `presentation()`·`countdown()`·`atFloor()`를 쓴다. 블록은 `features/ticket/DutchPriceBlock`이다(2026-09-23, S15P21B105-246). 예전 상세는 다음 인하 **시각**만 적어 홈 카드보다 정적이었다.
- 0초가 되면 `useListingDetail().refresh()`로 매물만 다시 읽는다. `reload()`는 로딩 화면을 거쳐 스크롤과 고른 양도 방식을 잃으므로 쓰지 않는다. 같은 경계가 그대로 오면 2초 뒤 한 번 더 묻고, 실패하면 가격을 두고 `다시 확인` 버튼을 둔다.
- 가격이 실제로 내려간 순간에만 숫자가 떨어지는 움직임(`.price-drop`, 동작 줄이기 설정 시 없음)과 `role="status"` 안내를 붙인다. countdown 자체에는 aria-live를 걸지 않는다.
- 최저가에 닿으면 `자동인하 종료 / 최저가`로 바꾼다. 예전에는 제목이 `자동인하 중`으로 남아 본문의 `최저가에 도달했어요`와 서로 모순됐다.

## 전체보기 `/dutch`

- `GET /api/home/dutch-listings`에 커서를 더해 홈과 같은 정렬로 잇는다(`LIST-DUTCH-009`). 실제 API에서만 연다.
- **0초가 되어도 스스로 다시 조회하지 않는다.** 넘겨 둔 페이지가 여럿이라 다시 받으면 보던 자리를 잃는다. 그 카드는 `가격 확인 중`이 되고 목록 위에 `가격 새로고침`이 나온다. 지난 카드가 있을 때만 그린다.

## Preview 검증

- `/design/home-dutch-preview.html`에서 진행 중, 최저가 도달, 빈 목록, 오류 후 재시도, 5초 경계 재조회 상태를 확인한다.
- preview loader는 HTTP 없이 계약과 같은 `{ items, pricedAt }` 스냅샷을 반환한다.
- preview 상세 경로만 기존 샘플 ID로 연결하고 production은 `/tickets/{listingId}`를 사용한다.

## 검증 명령

```bash
npm test -- --run src/api/homeDutch.test.ts src/features/home-dutch/HomeDutchSection.test.tsx
npm test
npm run build
npm run lint
```

실서버와 실제 모바일 기기 검증은 자동 테스트 및 브라우저 viewport 검증과 구분해서 기록한다.
