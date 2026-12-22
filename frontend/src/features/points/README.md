# 포인트 내역 (#77)

- Jira: S15P21B105-77. origin/develop ce084e0에서 별도 브랜치 시작.
- 근거: ESCROW-PT-003/005와 대응 AC, account-api.md §8 GET /api/users/me/points, ERD §3.27.
- `/my/points`는 기존 MY 포인트 메뉴에서 진입한다. KETIT 공통 카드·Button·AsyncState를 재사용한다.
- 실제 모드의 잔액은 GET /api/users/me의 pointBalance, 내역은 GET /api/users/me/points의 items를 사용한다. limit=20과 불투명 cursor만 전송한다.
- 원장 합산, 충전·출금, 수정·삭제, 임의 거래 필터는 없다. 서버의 최신순 정렬과 금액 부호를 그대로 표시한다.
- PENALTY_COMPENSATION은 판매자 페널티 보상 적립(판매자 취소와 판매자 귀책 분쟁 환불 둘 다, `ESCROW-PT-004` — 원장 줄로는 둘을 가를 수 없어 둘에 맞는 말을 쓴다), PURCHASE_REDEMPTION은 구매 사용, REDEMPTION_REVERSED는 환불 사용분 복원이다. refId를 모두 주문 ID로 해석하지 않는다.
- 화면 진입·새로고침 버튼은 첫 페이지와 잔액을 다시 조회한다. 결제/취소 화면에서 돌아오면 화면이 새로 열리므로 같은 방식이다. 백그라운드 원장 계산이나 무한 폴링은 없다.
- 탭 표시 복귀(`visibilitychange` → visible)와 bfcache 복원(`pageshow`의 `persisted`)도 다시 조회한다. 둘이 연달아 와도 1초 안의 복귀와 조회 중인 복귀는 한 번으로 센다. 창 `focus`는 듣지 않는다 — 알림을 보고 돌아올 때 세 신호가 겹쳐 요청이 2~3번 나갔다(#354).
- 복귀 재조회는 보던 위치를 바꾸지 않는다. 1페이지면 잔액과 첫 페이지를 다시 받아 새 내역을 반영하고, 다음 페이지로 넘어가 있으면 잔액만 새로 받고 보던 페이지는 그대로 둔다. 새 내역은 1페이지로 돌아가면(이전 페이지·새로고침) 그때 받는다. 조회 중에는 이전 잔액·내역을 그린 채로 둔다.
- 401/403·요청 오류 시 이전 잔액과 내역을 숨긴다. 토큰 변경 시 커서와 화면 상태를 초기화하며 이전 계정의 지연 응답을 무시한다. 400/422는 첫 페이지로 복구한다.
- VITE_USE_MOCK_API=false이면 실제 API, 그 외에는 예시 잔액 70,000P와 21개 내역이다. 이 화면의 고정 예시는 다른 화면의 예시 잔액과 독립적이며 결제에 반영되지 않는다.

## 검증

frontend에서 `npm test -- src/pages/my/PointsPage.test.tsx src/api/points.test.ts --maxWorkers=1 --testTimeout=15000 --reporter=dot`: 2개 파일 10개 통과.

`npm test -- --maxWorkers=1 --testTimeout=15000 --reporter=dot`: 전체 47개 파일 466개 통과.

`npm run build` 성공 (번들 500kB 초과 경고), `npm run lint` 오류 없음 (기존 Fast Refresh 경고 3개).

최종 브라우저 검증: 직접 URL 진입·새로고침, 잔액·부호·유형, 다음 페이지와 Enter 키로 이전 페이지 이동 확인. 360×800 및 393×852에서 가로 넘침 없음 (문서 폭 각각 345/378px), 페이지 버튼 중심의 hit-test로 하단 가림 없음 확인. 뷰포트 설정은 검증 후 복원했다. 실제 인증 서버/결제·환불 서버를 통한 종단 간 검증은 수행하지 않았다. 포인트 적립·사용·복원의 원장 트랜잭션 인수조건은 백엔드 검증 대상이다.

최종 추가 검증은 임시 테스트에서 통신 오류/500 재시도, pageshow/visibilitychange 재조회까지 확인했다. 기존 관련 테스트와 합쳐 3개 파일 23개 통과(중복 실행 포함), 임시 파일은 제거했고 제품 코드는 변경하지 않았다. 빈 목록과 401/403/API 오류는 테스트 대역으로 확인했으며 실제 서버 브라우저 검증으로 간주하지 않는다.
