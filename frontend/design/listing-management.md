# KETIT 매물 등록·관리 — S15P21B105-71

## 화면과 담당 범위

- `/sell`: 일반·더치 매물 등록. 공연 검색·추가 조회, 기존 회차 선택·직접 입력, 좌석·전달 방법·가격·설명.
- `/my/listings`: 내 매물 목록. 상태·숨김 필터와 커서 추가 조회, 수정·숨기기·영구 삭제·재활성화.
- `/sell/:listingId/edit`: 본인 매물 수정. 공개 상세가 차단되는 숨긴 매물은 관리 목록에서 먼저 재활성화한다.
- MY의 ‘내 매물 관리’와 판매 등록 화면에서 진입한다. 판매 내역도 `/my/listings`의 탭이고 `/my/sales`는 그리로 보낸다.

디자인은 `prototype_04_lastcall.html`의 KETIT 공통 토큰·버튼·입력·모달을 적용한다. 해당 HTML은 판매 폼 세부 시안을 제공하지 않으므로 필드와 상태 분기는 명세를 기준으로 구성했다.

## 기능 계약

근거: LIST-REG-001~007, LIST-SEAT-001~004, LIST-PRICE-001~006, LIST-DUTCH-007, LIST-STATE-002/003/006/009, LIST-DELIV-001/002.

- 숫자 입력에서 문자를 지워 다른 번호로 바꾸지 않는다. 지정석 중복을 검사하며 실제 연석은 판매자가 보증한다. 홀수 번호처럼 비연속 번호도 허용한다.
- 정가 파싱 성공 시 등급 정가를 표시하고 `faceValue`는 보내지 않는다. 실패 시 직접 입력이 필수다.
- 가격은 1매 기준. 일반 판매가·더치 시작가·최저가는 1,000원 단위이며 하락폭은 1원 단위도 허용한다. 배송비 입력 필드는 없다.
- 공연 회차는 한국 시간으로 입력하고 `+09:00`으로 전송한다. 공연기간·미래 회차를 검사한다.
- 공연·회차는 수정 불가. `NORMAL → DUTCH`만 전환 가능하다. 기존 DUTCH 조건은 보내지 않는다.
- PATCH는 실제 변경 필드만 보낸다. 상태가 AVAILABLE이 아니면 설명만 편집·전송한다. 버전 충돌 시 입력을 유지하고 명시적 최신 상태 조회로 초기화한다.
- 등록 전에 인증 계좌·사용 가능한 카드·판매자 상태를 읽는다. 클라이언트 확인 이후 상태 변경은 서버 오류로 처리한다. 카드의 ACTIVE 상태와 revocation NONE을 확인하며 다음 페이지도 조회한다.
- 숨김은 `deletedAt`으로 표시하고 상태 값을 새로 만들지 않는다. 영구 삭제는 복구 불가 확인을 받은 뒤 요청한다. 변경 성공 후 목록을 다시 조회하므로 매칭 직후 RESERVED/PAYMENT_PENDING/SOLD 같은 서버 상태를 임의로 AVAILABLE로 덮지 않는다.
- 실제 요청은 기존 API client와 인증 갱신을 재사용한다. DELETE 버전은 쿼리, hide/reactivate 버전은 JSON에 보낸다. 외부 금융 작업이 아니므로 Idempotency-Key를 추가하지 않는다.

## 로컬 확인

기존 `VITE_USE_MOCK_API` 설정을 유지한다.

- 기본 목업 모드: 위 세 화면이 동일 UI와 명세 형태의 예시 데이터로 동작한다. 등록·수정·숨김·삭제·복구는 메모리에서만 반영되고 새로고침하면 초기화된다. 화면에 미리보기임을 명시한다.
- 예시 공연은 검색 버튼으로 조회한다. `/my/listings`에는 일반 판매·더치·판매 완료·숨긴 매물 예시가 있다.
- API 모드: `VITE_USE_MOCK_API=false` 및 기존 API 주소 설정 후 개발 서버를 재시작한다. 실사용자 인증 및 서버 구현이 필요하다.
- 현재 checkout에는 매물 등록·관리 백엔드 구현이 없으므로 실제 서버와의 통합 완료로 표시하지 않는다. OCR은 #72, 가격제안은 #73, 주문 관리는 #83의 범위다.

## 검증과 남은 확인

- `npm run build`: 통과.
- `npm run lint`: 오류 없음, 기존 Fast Refresh 경고 3건.
- 전체 회귀: `npm test -- --maxWorkers=1 --reporter=dot` — 24개 파일, 319개 테스트 통과(추가 API 계약 테스트 작성 전).
- 실제 브라우저 연결은 Page.navigate 시간 초과로 실패했다. 모바일 360/393px·데스크톱 시각 확인과 네이티브 모달 포커스는 미검증이다.
- backend 실서버의 등록·수정·삭제·재활성화 및 인증 계좌·카드 연동은 미검증이다.
- 최종 영향 검증: `npm test -- src/features/sell/listingForm.test.ts src/features/sell/listingWorkspace.test.ts src/pages/SellCreatePage.test.tsx src/pages/MyListingsPage.test.tsx src/AppShell/AppShell.test.tsx --maxWorkers=1 --reporter=dot` — 5개 파일, 77개 테스트 통과. 기존 라우팅 테스트의 비동기 대기도 보완했다.
- 문서 검증: 요구사항 7개 문서의 매니페스트/AC 불일치 0건, API 경로 중복 0건. 금지어 검색은 기존 계획 문서의 검증 명령 2행만 검출했다. `git diff --check` 통과.
