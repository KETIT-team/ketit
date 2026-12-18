# 가격제안 화면 (#73)

기준: `docs/requirements/offer-chat-requirements.md`의 OFFER-OFFER-001~011/013, OFFER-RESV-001~007, `docs/api/offer-chat-api.md` §4~5, `docs/api/listing-api.md`의 매물 상세 표현, `docs/erd/getit-erd.md` §3.15.

## 진입과 미리보기

- 매물별: `/tickets/{listingId}/offers`, 판매자 관점은 `?role=SELLER`. 가격제안 도착 알림(`OFFER_RECEIVED`)은 이 판매자 관점 경로를 싣는다. 판매자가 자기 매물 화면에 역할 없이 들어오면(옛 알림·공유 링크) 판매자 관점으로 바꿔 연다 — 자기 매물에는 제안할 수 없어 구매자 관점은 늘 빈 화면이다. `?role=BUYER`처럼 역할을 직접 고른 주소는 그대로 둔다.
- 전체 목록: **구매 관리(`/my/purchases`)의 `가격제안` 탭**이다(2026-09-21). 제안은 아직 주문이 되지 않은 구매이므로 구매 내역과 한 화면에 둔다. 옛 `/my/offers`는 `?tab=offers`로 리다이렉트한다. 판매자가 받은 제안은 여기가 아니라 판매 관리의 매물 카드에서 `/tickets/{listingId}/offers?role=SELLER`로 연다.
- `VITE_USE_MOCK_API`가 `false`가 아니면 서버에 전송하지 않는 메모리 예시를 사용한다. `/tickets/7101/offers`에서 로그인 없이 제안 후 보낸/받은 제안 버튼으로 구매자·판매자를 전환한다. 새로고침 시 초기화된다.
- 실제 모드에서 같은 버튼은 로그인한 사용자의 BUYER/SELLER 목록 필터이며 다른 사용자를 가장하지 않는다. 매물별 화면에서는 **그 매물의 판매자 본인일 때만** 버튼을 그린다(`?role=SELLER`로 들어왔으면 BUYER로 돌아갈 길은 남긴다) — 남의 매물에 제안하러 온 구매자가 `내가 받은 제안`을 누르면 늘 빈 목록이었다.
- 최소 제안가는 `offerRules.minimumOfferPrice` 하나가 정한다. 서버가 준 `minOfferedPrice`가 정본이고 없을 때만 같은 식(`OFFER-OFFER-005`)으로 계산한다. 입력 안내와 검증이 이 값을 함께 써야 안내대로 적은 값이 거절되지 않는다.
- 기존 디자인용 티켓 상세는 문자열 ID를 사용하므로 별도 예시 매물로 이동한다는 표시를 붙였다. 실 API 상세는 실제 listingId로 이동한다.

## API와 상태 처리

- `api/priceOffers.ts`가 요청 계약을 소유한다. 사용처가 없는 예전 `chatApi`의 roomId/version 기반 가격제안 메서드는 제거했다.
- 상세 조회에도 인증 토큰을 보낸다. 제안 가능 여부와 남은 횟수는 서버 응답으로 판단한다. BUYER 목록은 모든 커서를 읽고 매물별로 필터링한다.
- 수락은 확인창을 열 때의 listingVersion을 보내며 충돌·네트워크 오류 후 자동으로 POST를 재전송하지 않는다. 최신 REST 조회가 실패하면 작업 버튼을 잠근다.
- 숨김/삭제 등으로 상세가 403/404여도 기존 제안 이력은 유지하며 해당 매물의 작업은 막는다.
- STOMP CONNECT 인증과 소유자 구독을 사용한다. 알림·재연결은 REST 재조회만 유발한다. 연결이 없어도 15초 주기 및 focus/online 재조회가 동작한다. 전체 판매자 목록에서 아직 제안이 없는 매물의 첫 제안은 주기 조회로 발견한다.
- 표시 타이머만으로 제안을 EXPIRED/PAID로 바꾸지 않는다. PAYMENT_PENDING이면 결제 결과 확인 중으로 표시한다. 예약 만료·다른 구매자 제안 거절·공개 가격 유지·동시성 잠금의 최종 보장은 서버 소유다.

## #82 결제 화면 인계

진입 계약은 `/checkout/{listingId}?priceOfferId={priceOfferId}`다. `CheckoutRoute`는 이 쿼리가 있으면 일반 공개가 구매 화면으로 보내지 않는다. BUYER 목록에서 본인 제안, listingId, ACCEPTED, RESERVED, 만료 시각을 확인하고 제안 단가와 수량을 표시한다.

실제 API 모드(2026-09-25, S15P21B105-315)에서는 이 진입을 `ApiCheckoutPage`가 받는다. 제안 단가는 URL이 아니라 `GET /api/price-offers?role=BUYER&listingId=`의 본인 제안 `offeredPrice`로 읽고, 그 제안이 `ACCEPTED`이고 `expiresAt` 전일 때만 결제 버튼을 그린다. 결제는 `POST /api/price-offers/{priceOfferId}/purchase`로만 나간다(본문에 `expectedUnitPrice` 없음, `trade-api.md` §4). 제안 쿼리가 붙은 진입은 번호가 잘못됐거나 제안을 못 찾아도 공개가 purchase로 떨어지지 않는다 — `CheckoutRoute.test.tsx`가 이를 고정한다. 옛 `?offerId=`도 같은 경로로 받는다.

목업 모드의 결제 화면에는 제안가 경로가 없어서, 목업에서는 여전히 이 쿼리를 제안 확인 화면(`OffersPage checkout`)으로 보내고 결제 버튼을 제공하지 않는다.

## 검증

frontend에서 실행:

- `npm test -- --maxWorkers=1 --testTimeout=15000 --reporter=dot`: 전체 29개 파일 / 339개 통과 (마지막 상세 403/404 처리 보강 전).
- `npm test -- --maxWorkers=1 --testTimeout=15000 --reporter=dot src/pages/OffersPage.test.tsx src/features/offers src/api/priceOffers.test.ts`: 보강 후 4개 파일 / 19개 통과.
- `npm run build`: 통과.
- `npm run lint`: 오류 없음. 기존 Fast Refresh 경고 3건.
- 실제 브라우저 미리보기에서 제안 등록 → 판매자 수락 확인 → 10분 예약 표시 → 구매자 제안가 결제 확인 화면 진입을 확인했다. 393px 결제 확인 화면과 360px 제안 목록에서 가로 넘침이 없었다.
- 문서 검증: ID/AC 불일치 0, API 제목 중복 0. 금지어 검색은 기존 계획 문서의 검증 명령 두 곳만 검출했다. 요구사항·API·ERD 계약은 변경하지 않았다.

실제 백엔드 REST/STOMP 및 결제 승인 연동은 검증하지 않았다. #72 OCR 브랜치를 가져오지 않고 develop에서 독립적으로 작업했다.

## 최신 develop 통합 검증 (2026-09-03)

- 공연 상세 라우트와 최신 매물 상세 UI를 보존하고 가격제안 버튼을 전용 offers 화면으로 연결했다.
- 전체 테스트: 31개 파일, 350개 통과. 실행 명령은 위 전체 테스트 명령과 같다.
- build 통과, lint 오류 없음(기존 경고 3건).
