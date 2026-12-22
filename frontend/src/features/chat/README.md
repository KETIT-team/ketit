# 주문 채팅 (#74)

- 브랜치: `feature/S15P21B105-74-order-chat`
- 시작 기준: `origin/develop 63c667f4e83d82ae6a1d8f5da6ac5c4440ce2883` (fetch 후 직접 분기, #77 병합 포함)
- 근거: Jira S15P21B105-74, OFFER-CHAT-001/004~010 및 대응 AC, offer-chat-api.md §2·3·5, getit-erd.md §3.22~24.
- Jira #58은 완료이며 현재 develop에 ChatController, ChatService, ChatWebSocketConfig, ChatStompInterceptor가 존재한다.
- MR에서 리뷰하며 직접 merge하지 않는다.

## 계약 대조

| 항목 | 명세/백엔드 | 프론트 적용 |
|---|---|---|
| 텍스트 | POST /api/chat-rooms/{roomId}/messages, JSON type=TEXT/text | 기존 잘못된 content 요청을 정본으로 교체 |
| 사진 | 같은 POST, JSON payload와 images를 한 multipart 요청으로 전송 | FileAttachment 및 attachmentPolicies.chat 재사용. 독립 업로드 API 없음 |
| 읽음 | POST /api/chat-rooms/{roomId}/read, lastReadMessageId | 최신 메시지 위치가 보일 때 요청. 응답 ID로만 읽음 위치 갱신 |
| 복구 | GET messages?afterMessageId=...&cursor=... | hasNext=false까지 복구, messageId로 중복 제거 |
| 실시간 | /ws-chat, CONNECT Authorization, /sub/chat-rooms/{roomId} | STOMP 알림 수신만 구현, SEND 경로 없음 |
| 사진 조회 | GET /api/chat-images/{imageId}, 참여자 인증 필수 | 기존 apiBlobRequest로 인증 다운로드, object URL 해제 |
| 주문 식별자 | 주문 상세에는 chatRoomId 필드가 없음 | GET chat-rooms의 orderId를 찾아 해당 roomId로 이동. 필드나 API 신설 없음 |

채팅 범위의 REST·WebSocket 계약을 바꿔야 하는 차이는 발견하지 않았다. 기존 프론트의 content 요청·본문 없는 read와 결제 전 가격제안 채팅 시안은 정본과 달라 교체했다. 문서의 방 상세 listingStatus 예시 PAID는 실제 listing 상태와 달라 화면에서 상태를 추정하는 근거로 사용하지 않는다.

사진 업로드와 메시지 생성은 원자적인 한 요청이다. 이미지 형식·용량·개수 오류가 명시되면 업로드 거부로 안내한다. 네트워크/서버 응답 불명확 상태에서는 업로드와 저장 중 어느 단계가 성공했는지 추정하지 않으며 파일을 보존하고 자동 재전송하지 않는다. 채팅 전송에는 명세상 409 계약이 없으므로 새 상태 충돌 규칙을 만들지 않았다.

## 사용자 흐름

- MY의 주문 채팅, 공통 메뉴 /chat → 구매·판매 채팅방 목록 → /chat/{roomId}.
- /trade/{숫자 orderId}는 기존 tradeApi.order로 서버 주문을 조회하고 실제 방 목록의 식별자를 확인해 이동한다. 이전 문자열 ID의 거래 프로토타입은 유지한다.
- 숫자 주문 화면은 #74 진입에 필요한 읽기 전용 주문 요약이다. 주문 상태 전환 전체를 중복 구현하지 않는다.
- 되돌릴 수 없는 조작은 모두 바텀시트로 한 번 더 묻는다 — 구매확정·수령 확인·티켓 전달 완료·판매 취소(S15P21B105-338). 판매 취소 시트는 사유를 적은 뒤 열리며 페널티 `floor(총액 × 0.1)`(ESCROW-PT-001)과 되돌릴 수 없음을 적는다.
- `다음 할 일`에 `autoConfirmAt` 기한을 한 줄로 적는다. 이 값은 자동확정 시각이자 분쟁 접수 기한이다(AP-ORDER-003, ESCROW-STATE-006). 주문 상세의 `dispute`가 아직 `null`이라 분쟁 중인 구매자는 `GET /api/disputes` 첫 페이지에서 이 주문의 분쟁을 찾아 상세로 가고, 못 찾으면 `/my/disputes`로 간다.
- `/trade/:orderId` 백바에는 채팅 버튼을 두지 않는다. 크롬은 보는 사람의 역할도 방 id도 몰라 판매자에게도 `판매자와 채팅`을 띄우고 채팅 목록으로만 보냈다. 방 진입은 본문의 `주문 채팅으로`가 맡는다.
- 최초 최신 20개 → 이전 커서 추가 조회 → 서버 createdAt/messageId 정렬, 중복 제거.
- 방은 최신 메시지 위치에서 연다(PUSH·POP 모두). 첫 페이지를 그린 뒤 rAF에서 문서 끝 지점을 `scrollIntoView({ block: 'end', behavior: 'auto' })`로 맞춘다 — ScrollRestoration의 진입 복원보다 뒤에 돈다. 그래야 최신 메시지 위치가 보여 읽음 요청이 나간다.
- 새 최신 메시지는 내가 보낸 것이면 항상, 상대가 보낸 것이면 맨 아래 120px 이내에 있을 때만 따라 내려간다. 이전 페이지 추가는 최신 ID를 바꾸지 않으므로 기존 위치 보존(scrollBy)만 적용된다.
- 따라 내려가지 않은 상대 메시지가 있으면 입력창 바로 위에 `새 메시지 ↓` 알약을 띄운다. 누르면 최신 위치로 내려가고, 직접 스크롤해 맨 아래 120px 이내에 오면 사라진다. 알약은 `OrderChatComposer`의 `children`으로 입력창 상자에 붙인다 — 모바일에서 입력창이 fixed라 페이지는 그 높이를 모르고, 첨부 미리보기로 높이가 늘어도 겹치지 않아야 한다.
- 상대 새 메시지는 위치와 무관하게 `aria-live=polite` 영역에 한 줄(`<닉네임>님의 새 메시지: <본문 80자>` 또는 `사진 n장`)로 알린다. 화면 상태가 아니라 스크린리더 출력이라 DOM에 직접 쓴다.
- 사진 전송 중에는 입력창 위에 스피너와 `사진 n장 보내는 중…`(`role=status`)을 둔다. 퍼센트는 없다 — `apiRequest`가 fetch라 업로드 진행 이벤트가 없고, 이 요청 하나만 XHR로 돌리면 토큰 갱신·오류 해석을 따로 두게 된다. 공통 첨부의 `업로드 중입니다.`와 겹치지 않도록 첨부에는 `busy` 대신 `disabled`만 넘긴다.
- 방 목록의 `판매`·`구매`·`안읽음`은 받은 페이지를 화면이 거른다(`GET /api/chat-rooms`에 안읽음 필터가 없다). 걸러서 빈 페이지 뒤에 다음 페이지가 있으면 이어서 불러오고, `선택한 채팅방이 없어요`는 남은 페이지가 없을 때만 띄운다. 건너뛴 페이지는 `이전 페이지`가 다시 밟지 않는다(`features/common/useCursorPages`). 리뷰 작성 대상 목록(`ReviewOrdersPage`)도 같다.
- Enter 전송, Shift+Enter 줄바꿈, 한글 조합 중 Enter 전송 방지, 공백 차단, 2,000자 제한.
- 전송 응답을 받아야 입력을 비운다. 실패 시 텍스트·사진을 보존한다. 인증/권한 상실 시 대화 표시를 중단한다.
- JPEG/PNG 최대 5장·장당 5MB. 미리보기와 첨부 잠금은 #64 공통 구현을 재사용한다.
- 받은 사진은 누르면 전체 화면 뷰어(`Modal`의 `viewer`)로 크게 본다. 파일명은 화면에 적지 않고 `alt`·버튼 이름(`사진 크게 보기: <파일명>`)으로만 남긴다. 뷰어는 같은 object URL을 써서 다시 받지 않는다.
- 메시지별 읽음/온라인/타이핑 표시·가격제안·결제·메시지 수정/삭제/반응은 없다. 안 읽은 수는 방 목록의 서버 필드만 표시한다.
- 방/토큰 변경 시 구독 해제, 이전 비동기 결과 및 다른 방 이벤트 차단.
- 실시간 연결은 3회 실패 후 멈추고, 화면이 다시 보이거나(`visibilitychange` → visible) 네트워크가 돌아오면(`online`) 실패 횟수를 초기화해 다시 붙는다. 연결 중·재시도 대기·연결됨 상태에서는 이 이벤트를 무시하므로 구독이 겹치지 않는다. 명시적 `다시 시도`도 유지한다. STOMP ERROR에는 자동 재연결을 중단하고 이 이벤트로도 재개하지 않는다. 서버가 확인 신호를 못 받아 끊은 것(`Session closed.`)만은 다시 붙는다.
- 화면을 가리면(`visibilitychange` → hidden) 방 구독을 풀고, 다시 보이면 구독한 뒤 REST로 채운다. 서버는 구독 중인 사람에게 푸시를 보내지 않기 때문이다(OFFER-CHAT-012). 가려진 동안 연결이 끊기면 보일 때까지 다시 붙지 않는다.
- 끊긴 동안 거래 정보 아래에 `연결이 끊겼어요 · 다시 연결하는 중…`(재시도 중) 또는 `연결이 끊겼어요.` + `다시 시도`(멈춤)를 `aria-live=polite`로 표시한다.
- 재연결 직후 REST 복구. 실패 시 기존 대화 보존, 명시적 재조회. 복구 완료 전 받은 이벤트도 중복 제거한다.
- 읽음 오류는 별도 재시도이며 일반 네트워크 실패가 입력을 막지 않는다.
- 입력기는 하단 고정 대신 문서 흐름에 두고 safe-area 여백을 적용한다. 가상 키보드 위에 고정 바가 겹치는 구조를 피한다.
- 전송 중에도 입력창을 disabled·readOnly로 바꾸지 않는다. 편집 불가 칸이 되면 Android(삼성 키보드 포함)가 메시지마다 키보드를 내린다. pending 동안은 onChange만 버린다. 전송 버튼은 mousedown 기본 동작을 막아 탭해도 포커스가 입력창에 남고, 입력창에는 enterKeyHint="send"를 둔다. 검색 챗봇·자동구매 챗봇의 ChatComposer도 같다.

## 실제 연동과 미리보기 구분

현재 기본 VITE_USE_MOCK_API 설정은 미리보기이다. 실제 API 호출을 사용하는 코드는 구현했지만 실제 서버 연동 완료가 아니다. VITE_USE_MOCK_API=false와 실제 VITE_API_BASE_URL, 유효한 계정·결제 후 주문/채팅방이 필요하다. 별도 WS 주소를 발명하지 않고 API origin의 /ws-chat을 사용한다.

검증 당시 localhost:5173만 실행 중이고 8080 백엔드·3306 DB는 실행 중이지 않았다. 실제 MySQL 저장·참여자 권한·두 계정 간 실시간 전달·서버 재연결은 미검증이다. 프론트 테스트 더블은 백엔드 AC 통과의 증거가 아니다.

미리보기는 계약 형태의 방 7781(구매자, 주문 9107), 7782(판매자, 주문 9108), 7783(빈 방)을 제공한다. 기존 #76 예시 주문 조회를 재사용한다. 데이터는 메모리에만 있으며 새로고침 시 초기화된다. preview transport는 실제 연결이나 가짜 상대방 응답을 생성하지 않는다. 실제 모드에는 프론트 자체 메시지 원장이나 영속 저장소가 없다.

## 변경 파일

기준 경로는 frontend/src이다.

| 파일 | 역할 |
|---|---|
| api/chat.ts, api/chat.test.ts | 기존 REST client 계약과 인증 이미지 조회 |
| features/chat/workspace.ts | 명세 형태 preview 및 기존 방 식별자 조회 |
| features/chat/transport.ts, transport.test.ts | STOMP 구독·해제·유한 재연결 |
| features/chat/messages.ts, messages.test.ts | 정렬·중복/타방 이벤트 제거 |
| features/chat/useOrderChat.ts | 메시지 조회·복구·읽음 상태 |
| features/chat/MessageList.tsx | 대화 및 인증 사진 표시 |
| features/chat/OrderChatComposer.tsx | 텍스트/사진 전송, 공통 첨부 사용 |
| features/chat/ChatFeedback.tsx | 오류·로그인 복귀·미리보기 안내 |
| features/chat/OrderChatLink.tsx, OrderChatSummary.tsx | 주문 조회와 실제 방 진입 |
| pages/ChatListPage.tsx, ChatRoomPage.tsx | 기존 시안을 주문 채팅으로 교체 |
| pages/TradePage.tsx, pages/my/MyHomePage.tsx | 기존 진입 구조 연결 |
| pages/OrderChat.test.tsx | UI·복구·오류·식별자 회귀 테스트 |
| pages/ChatPages.test.tsx | 폐기된 결제 전 협상 시안 테스트 제거, 예약구매 챗봇 테스트 유지 |
| AppShell/AppShell.test.tsx | 새 제목·비동기 조회에 맞게 라우트 검증 갱신 |
| features/chat/README.md | 계약·검증 및 미검증 기록 |

백엔드·요구사항·API 명세·공통 인증·첨부·가격제안·리뷰·포인트 구현은 변경하지 않았다.

## 브라우저 검증

미리보기 실제 브라우저에서 구매자/판매자 화면, 빈 방, 이전 메시지 로드, Enter 전송, Shift+Enter, Tab 포커스, 다른 방 이동, 숫자 주문 상세→실제 방 연결, 직접 URL 및 새로고침을 확인했다. 최초 20개에서 이전 4개와 전송 1개를 더했을 때 25개, 전송 메시지 중복 0개였다.

- 360×800: 문서 너비 345px, 전송 버튼 위치 y=473~517px, 중심 hit-test 통과.
- 393×852: 문서 너비 378px, 긴 메시지 줄바꿈 및 입력 영역 노출 확인.
- 데스크톱 1280px: 문서 너비 1265px, 대화·입력 조작 확인.
- 화면 폭 검증은 데스크톱 브라우저 viewport 변경이다. Android/iOS 실제 소프트 키보드, safe-area 실측은 미검증이다.
- OS 파일 선택과 실제 브라우저 이미지 전송은 미검증이다. 파일 선택/보존/전송/인증 다운로드 흐름은 자동 테스트로 확인했다.
- 브라우저에서 실제 WebSocket 단절/복구는 미검증이다. transport 및 REST 복구는 자동 테스트로 확인했다.

## 자동 검증 결과 (2026-09-03)

PowerShell에서 NODE_OPTIONS=--max-old-space-size=512, RAYON_NUM_THREADS=1을 사용했다.

| 명령 | 결과 |
|---|---|
| npm test --prefix frontend -- --maxWorkers=1 src/api/chat.test.ts src/features/chat src/pages/OrderChat.test.tsx | 채팅 관련 4파일 39개 통과 |
| npm test --prefix frontend -- --maxWorkers=1 --testTimeout=15000 --reporter=dot | 전체 51파일 498개 통과 |
| npm run build --prefix frontend | 통과. 번들 549.84kB, 500kB 경고 있음 |
| npm run lint --prefix frontend | 오류 0, 기존 Fast Refresh 경고 3개(AuthProvider/CategoryTabs/store). 새 경고 0 |
| 문서 규칙 검증 | 요구사항/AC 불일치 0, 중복 API 헤딩 0, 금지어는 기존 계획서 검증 명령 2행만 검출 |

초기 전체 테스트에서는 바뀐 채팅 제목을 기대하지 않던 라우트 테스트 2개가 실패했다. 새 화면 제목 및 비동기 로딩에 맞춰 갱신 후 통과했다. 읽음 요청 중 추가 메시지가 보이는 경우를 보완하고 중복 읽음/전송·재연결 회귀 테스트를 포함했다.

프론트 구현 진행을 막는 명세 충돌은 없다. 실제 서버·두 참여자 WebSocket·모바일 실기기 연동 완료 판정은 위 미검증 항목을 확인한 뒤 가능하다. Jira는 진행 중으로 두었다.

통합 전송 UX: 공통 FileAttachment의 compact 배치를 사용해 입력창 옆 사진 첨부 버튼과 전송 버튼을 하나씩 배치한다. 첨부가 있으면 이미지만 보내며 기존 텍스트는 보존한다. 취소 또는 사진 전송 성공 후 텍스트를 이어 쓸 수 있다. 공통 첨부 포함 45개 테스트를 통과했다. 360px·393px·데스크톱에서 단일 전송 버튼과 텍스트 전송을 재검증했다.


