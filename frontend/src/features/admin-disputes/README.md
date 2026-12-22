# 관리자 분쟁 심사 (#85)

시작 기준: origin/develop `76656bb1095642c46b8bac6a7f91e5cf9742300b`.

실제 경로는 `/admin/disputes`, `/admin/disputes/:disputeId`다. 로그인 응답 role을 AuthProvider에서 전달하며 ADMIN 외에는 API 호출 전에 차단한다. 서버의 401/403은 별도로 표시한다. 서버 권한 검사를 대체하지 않는다.

목록은 order-api.md의 상태 필터·커서 계약, 상세와 증빙은 기존 분쟁 경로, 주문은 tradeApi.order, 회원은 account-api.md의 관리자 프로필을 사용한다. 이메일·전화번호·포인트 등 심사에 불필요한 값은 표시하지 않는다. 신고 거래 채팅은 분쟁 ID로 연결된 관리자 전용 경로에서 읽기 전용으로 조회하며 참여자의 읽음·숨김 상태를 바꾸지 않는다. 판정은 확인 모달 후 두 version과 Idempotency-Key를 전달한다. 자동 재전송하지 않으며 성공·충돌·불명확한 실패 모두 상세를 다시 확인한다. 409 후에는 사람이 다시 판정해야 한다. 선택 판정 메모는 서버에 저장되고 관리자 상세에만 표시된다. 수정·삭제·부분 환불·관리자 메시지 전송·관리자 증빙 업로드는 없다.

## develop 계약 재확인 (2026-09-04)

최신 origin/develop `4f2ced601047f7bcce623c2dd3574fe297f96349`를 #85에 충돌 없이 merge했다. 기존 BE #48 목록 응답 불일치는 **해결됨**.

- `GET /api/admin/disputes`는 `{items,nextCursor,hasNext}`를 반환한다.
- `disputeId`, `orderId`, `evidenceCount.image/video`, resolution/orderStatus/buyerId/sellerId/totalAmount/deliveryMethod/sessionStartsAt/settlementState/refundState/status/version/orderVersion이 정본과 일치한다.
- 2026-09-28: 목록 카드가 번호만 보여 어느 거래인지 알 수 없었다. 응답에 `performanceTitle`·`buyerNickname`·`sellerNickname`을 더하고(order-api.md `GET /api/admin/disputes`) 카드는 공연명·공연 일시·결제액·닉네임을 앞에, 번호를 맨 아래 한 줄에 둔다.
- 서버는 limit+1을 조회하고 마지막 반환 항목의 createdAt/id로 cursor를 생성한다. 마지막/빈 페이지는 nextCursor=null, hasNext=false다. ASC 정렬 및 동점 id 조건이 있다.
- 기존 FE 실제 transport는 이 계약을 그대로 사용한다. 배열 보정, 필드 fallback, pagination 추정, production mock fallback은 추가하지 않았다. 제품 코드 수정 없음.
- 계약 코드 대조와 실서버 검증은 다르다. 로컬 backend/.env 및 frontend/.env가 없고 기본 8080 서버가 실행되지 않아 실제 ADMIN/USER 계정·목록·상세·증빙·판정·409 연동은 미검증이다. 테스트 서버 주소 및 안전한 계정/데이터 준비가 필요하다.
- 판정 note는 선택 입력이며 서버가 앞뒤 공백을 제거하고 최대 500자로 검증해 저장한다. 판정 관리자·메모는 관리자 상세에만 표시하고 처리 시각은 거래 당사자 상세에도 표시한다.
- `전액 환불 승인` 확인창은 판매자에게 걸리는 결과를 한 줄로 말한다 — 판매자 귀책 사유는 페널티 금액(`ESCROW-PT-004`), 허위 연석은 판매 정지(`AP-ORDER-006`), 기타는 말하지 않는다. 판정은 되돌릴 수 없어서다. 규칙은 `api.ts`의 `sellerOutcomeOfRefund` 하나다.
- 관리자 프로필 #37, 분쟁 상세/증빙/판정 및 주문 상세 경로는 backend에 존재한다. 실제 인증 서버/관리자 계정으로 호출한 것은 아니므로 실서버 통합 완료로 볼 수 없다.
- 증빙은 인증된 다운로드 경로다. 만료 presigned URL 계약은 없다. 401/403/404/네트워크/파일 조회 실패를 파일 단위로 표시하고 같은 보호 경로로 다시 조회한다.

## 격리된 UI 검증

mock 모드에서만 `/design/admin-disputes` 및 `/design/admin-disputes/88`을 연다. ADMIN/USER 예시 역할, 오류 시나리오, 빈 목록을 선택하고 조회를 다시 실행한다. version/orderVersion 오류는 다음 판정 때 한 번 발생한다. 실제 인증·금융 요청을 보내지 않으며 새로고침 시 예시 상태가 초기화된다. 실제 `/admin` 경로는 mock-token을 ADMIN으로 승격하지 않는다.

증빙의 `AttachmentPreview`는 #64 FileAttachment에서 추출 없이 named export하여 재사용한다. 업로드/선택 UI는 관리자에게 노출하지 않는다. 브라우저 검증에서 기존 Modal의 경계 Tab 이동 시 포커스 이탈을 확인하여 공통 Modal에 Tab/Shift+Tab 순환을 보완했다. native dialog의 배경 비활성화·Escape·포커스 복귀는 유지한다.

## 검증 결과

- `npm run test -- src/features/admin-disputes src/features/common/Modal.test.tsx src/features/common/FileAttachment.test.tsx src/auth/AuthProvider.test.tsx --maxWorkers=2`: 관련 47개 통과 (#85 기능/API 32개 포함).
- `npm run test -- --maxWorkers=2`: 최신 develop f0472b6 반영 후 전체 56개 파일, 541개 테스트 통과.
- `npm run build`: 통과. 기존 번들 500 kB 초과 경고가 있다.
- `npm run lint`: 오류 0개, 기존 Fast Refresh 경고 3개.
- 브라우저 preview: 목록·커서·빈 상태·403/재조회·회원·증빙·승인/거절·성공 갱신·orderVersion 충돌 재조회·직접 진입 및 새로고침 확인. version 충돌과 나머지 API 오류는 자동 테스트로도 검증했다.
- 360px/393px/1440px에서 가로 넘침을 확인하지 못했다. 모바일 모달 가림, Tab/Shift+Tab 순환, Escape 복귀를 확인했다. 실제 모바일 기기의 소프트 키보드는 미검증이다.
- 실제 관리자 계정으로 REST·파일 다운로드·금융 판정을 수행하지 않았다. 기존 목록 계약 blocker는 해소됐지만 실제 서버 핵심 목록/상세 통합 검증은 아직 남아 있다. 프론트 preview 통과를 실서버 통합 완료로 간주하지 않는다.

## 최신 merge 후 재검증

- 관련 명령: `npm run test -- src/features/admin-disputes src/features/common/Modal.test.tsx src/features/common/FileAttachment.test.tsx src/auth/AuthProvider.test.tsx --maxWorkers=1`: 5개 파일 47개 통과, 22.06초.
- `npm run test -- --maxWorkers=1`: 56개 파일 541개 통과, 115.47초. NODE_OPTIONS=--max-old-space-size=512 사용.
- `npm run build`: 통과, JS 581.37 kB 번들 경고. `npm run lint`: 오류 0, 기존 경고 3.
- Edge headless preview 360/393/1440px에서 목록→상세→증빙 로드→승인 확인 Modal 확인. 가로 넘침 없음, Shift+Tab/Tab trap 및 Escape 후 trigger focus 복귀 모두 통과. 실제 모바일 키보드/스크린리더 및 모든 긴 데이터 조합은 미검증.
- #90 Modal 후속은 #85 수정으로 로컬 재검증 통과. develop 병합 후 최종 통합 확인이 필요하다.
- 문서 검사: manifest/AC mismatch 0, endpoint 중복 0. 금지어 검색은 기존 계획 문서 2026-08-26-automatic-purchase-design-artifacts.md 368/847행 패턴 2건(이번 변경 아님). git diff --check 통과.
- Draft 유지: 계약/FE transport는 일치하지만 실서버 ADMIN 인증과 핵심 목록/상세 검증이 아직 없다. 금융 판정만 미검증인 상황이 아니므로 Ready 전환 조건을 충족하지 않았다. Jira 진행 중 유지.
