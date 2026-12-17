# KETIT

**못 가게 된 공연 표를 정가 이하로 넘기고, 원하는 조건의 표가 나오면 자동으로 사 주는 서비스입니다.**

SSAFY 팀 프로젝트 · 6명 · 6주 · Spring Boot 4 / Java 21 / MySQL 8.4 / React 19

| 자동인하 — 팔릴 때까지 가격이 내려갑니다 | 자동구매 — 조건을 걸면 결제까지 끝납니다 | 검색 — 공연별로 묶어 정가와 비교합니다 |
|:---:|:---:|:---:|
| <img src="assets/readme/auto-discount.png" width="250" alt="자동인하 티켓 상세. 정가 110,000원, 현재 96,000원, 29분 51초 뒤 93,000원"> | <img src="assets/readme/auto-purchase.png" width="250" alt="자동구매 목록. 60,000원 이하 1매, 120,000원 이하 2매 조건이 대기 중"> | <img src="assets/readme/search.png" width="250" alt="레미제라블 검색 결과. 매물 3건이 정가와 함께 낮은 가격순으로 보인다"> |

<sub>로컬에서 실제 API와 시드 데이터로 찍은 화면입니다. 공연과 가격은 예시입니다.</sub>

## 왜 만들었나

**파는 사람은 급합니다.** 공연 표는 공연이 끝나면 0원이 됩니다. 예매처에 취소하면 공연에 가까울수록 많이 떼입니다. [공정위 기준](https://mediahub.seoul.go.kr/archives/592592)으로 10일 전에는 전액을 돌려받지만, 1일 전에는 30%, 당일에는 90%를 뗍니다.

**사는 사람은 계속 봐야 합니다.** 매진된 공연의 표는 언제 나올지 모르니 새로고침을 반복하게 됩니다.

KETIT은 이 두 일을 대신합니다. 판매자가 건 가격은 시간이 지나면 내려가고, 구매자가 걸어 둔 상한과 만나는 순간 거래가 이뤄집니다.

### 수요가 있나

| 질문 | 확인한 자료 |
|---|---|
| 시장이 있나 | 티켓베이 거래는 2024년 29만 8,253건에서 [2025년 80만 9,235건](https://www.gcn.kr/news/articleView.html?idxno=53099)으로 늘었습니다. |
| 왜 파나 | 판매 경험자 150명 중 [63.3%가 일정이 맞지 않아서, 10%가 이익을 얻으려고](https://www.dt.co.kr/article/11621397) 팔았습니다(한국소비자학회, 2024). |
| 왜 사나 | 같은 조사에서 가장 많은 이유는 공식 예매처 매진(40%)이었습니다. |

이 숫자를 그대로 우리 수요로 볼 수는 없습니다. 티켓베이 거래의 [45.9%는 상위 1% 판매자](https://www.news-home.co.kr/news/articleView.html?idxno=76013)의 것이라 업자 거래가 섞여 있습니다. **KETIT을 실제로 쓸 사람이 얼마나 되는지는 아직 검증하지 못했습니다.**

### 암표와 무엇이 다른가

- **정가보다 비싸게 올릴 수 없습니다.** 서버가 등록과 수정을 거절합니다. 정가는 공연예술통합전산망(KOPIS)에서 가져오고, 읽지 못한 공연만 판매자가 적습니다.
- **판매자는 구매확정 뒤에 돈을 받습니다.** 문제가 있으면 그 전에 신고해 정산을 막을 수 있습니다. 확정하지 않으면 공연 시작 24시간 뒤 자동으로 확정됩니다.
- **판매하려면 휴대전화, 본인 계좌, 결제 카드를 모두 등록해야 합니다.**

공연법이 금지하는 것은 *구입한 가격*보다 비싸게 파는 행위이고, KETIT이 막는 기준은 *정가*입니다. 그래서 할인받아 산 표를 정가에 파는 경우는 막지 못합니다.

## 핵심 기능

- **자동구매**: 공연, 매수, 장당 최대가격과 카드를 등록하면 서버가 맞는 매물을 찾아 결제합니다. 먼저 등록한 사람부터 사고, 최대 24시간까지 기다립니다. 조건을 고치면 줄 맨 뒤로 갑니다.
- **자동인하**: 시작가, 최저가, 내리는 폭과 간격을 정하면 가격이 알아서 내려갑니다.
- **챗봇 검색**: "다음 주 주말 저녁 콘서트"처럼 말하면 검색 조건으로 바꿉니다. 찾는 공연이나 날짜가 없으면 엉뚱한 결과 대신 같은 종류의 다른 값을 권합니다.
- **그 밖에**: 가격제안, 채팅, 거래 리뷰, 분쟁 심사, 티켓 사진 자동 입력, 웹 푸시와 문자 알림

## 왜 이렇게 만들었나

| 문제 | 선택 | 이유 | 코드 · 테스트 |
|---|---|---|---|
| 표 한 장을 여러 명이 동시에 산다 | 매물 행을 잠그고 자동구매는 조건부 UPDATE로 선점 | 모든 구매가 같은 매물 행을 지나가므로 DB 잠금만으로 순서가 정해집니다. 따로 운영할 잠금 서버가 없습니다. | [코드](backend/src/main/java/com/getit/matching/MatchClaimService.java) · [테스트](backend/src/test/java/com/getit/matching/AutomaticPurchaseMatchingTest.java) |
| 결제 응답이 느리거나 사라진다 | 결제사 호출을 트랜잭션 밖에서 하고, 결과를 모르면 실패로 적지 않음 | 응답을 기다리는 동안 DB 잠금을 잡지 않습니다. 토스는 같은 멱등키로 다시 물어 결과를 확정합니다. | [코드](backend/src/main/java/com/getit/payment/PaymentOrchestrator.java) · [테스트](backend/src/test/java/com/getit/purchase/PurchaseApiTest.java) |
| 같은 정산이 두 번 이체될 수 있다 | 이체 전에 조건부 UPDATE로 한 번만 선점 | 이체 API에는 멱등키가 없어 두 번 부르면 두 번 나갑니다. 선점에 성공한 쪽만 이체합니다. | [코드](backend/src/main/java/com/getit/settlement/SettlementTransactions.java) · [테스트](backend/src/test/java/com/getit/settlement/SettlementExecutionTest.java) |
| 내려가는 가격을 어떻게 맞추나 | 가격을 저장하지 않고 조회할 때 계산 | 주기적으로 갱신하면 화면의 가격과 결제 가격이 어긋날 수 있습니다. 거래가 된 순간의 가격만 주문에 남깁니다. | [코드](backend/src/main/java/com/getit/matching/DutchPricer.java) · [테스트](backend/src/test/java/com/getit/matching/MatchRulesTest.java) |
| AI가 없는 공연을 말할 수 있다 | AI는 문장에서 조건만 뽑고, 서버가 실제 데이터와 대조 | AI에 DB를 열어 주지 않습니다. AI가 응답하지 않으면 일반 검색어로 찾습니다. | [코드](backend/src/main/java/com/getit/search/SearchChatService.java) · [테스트](backend/src/test/java/com/getit/search/SearchChatApiTest.java) |
| H2에서는 되고 MySQL에서는 안 된다 | 통합 테스트를 실제 MySQL에서 실행 | 잠금과 JSON, 시각 정밀도가 DB마다 다릅니다. Testcontainers로 MySQL 8.4를 띄웁니다. | [설정](backend/src/test/java/com/getit/TestcontainersConfiguration.java) |

Redis나 Kafka는 쓰지 않았습니다. 서버 한 대로 운영하는 규모에서는 DB만으로 충분하다고 봤습니다. 서버를 늘릴 때 바꿔야 할 곳은 [백엔드 지침의 운영 제약](backend/CLAUDE.md#운영-제약)에 적어 두었습니다.

### 맞는 표를 놓치지 않는 방법

자동구매는 매물이나 구매 조건이 등록될 때 바로 짝을 찾습니다. 서버가 잠시 꺼져 놓친 짝은 1분마다 다시 찾습니다. 처음에는 후보를 200건, 다시 찾을 매물을 가장 오래된 100건까지만 봤습니다. 안 팔리는 매물이 앞자리를 차지하면 뒤쪽은 영영 확인되지 않았습니다.

지금은 건수를 자르지 않습니다. 대신 **잠그지 않고 먼저 맞춰 보고, 짝이 있는 매물만 잠급니다.** 매분 모두 확인해도 다른 사람의 구매를 막지 않습니다. ([코드](backend/src/main/java/com/getit/matching/AvailableRecoveryScanner.java) · [테스트](backend/src/test/java/com/getit/matching/AutomaticPurchaseMatchingTest.java))

| 구매 가능한 매물 5만 건, 대기자 1만 명 | 전 | 후 |
|---|---:|---:|
| 놓친 짝 2,798건 중 다시 찾은 것 | 14건 | 2,798건 |
| 놓친 짝이 없을 때 한 번 확인하는 시간 | 0.14초 (100건) | 약 1초 (전부) |

<sub>노트북에서 만들어 넣은 데이터로 잰 값입니다. "전"의 14건은 예전 방식이 볼 수 있던 가장 오래된 100건에 들어 있던 수입니다.</sub>

### 느린 조회를 줄인 방법

매물 10만 건을 넣고 재 보니 느린 이유는 대부분 **결과에 쓰지 않을 데이터까지 읽는 것**이었습니다. 응답 내용은 그대로 두고 읽는 양만 줄였습니다.

| 조회 | 전 | 후 | 원인 → 고친 것 |
|---|---:|---:|---|
| 검색 첫 화면 | 742ms | 140ms | 고르지 않은 조건의 건수까지 일곱 번 집계 → 고른 조건만 집계 ([코드](backend/src/main/java/com/getit/search/SearchRepository.java)) |
| 검색 조건 목록 | 609ms | 318ms | 집계마다 쓰지 않는 표까지 조인 → 필요한 표만 조인 |
| 인기 공연 | 343ms | 44ms | 모든 공연의 매물을 센 뒤 20개만 사용 → 20개를 먼저 고르고 그 매물만 집계, 인덱스에 회원 번호 추가 ([코드](backend/src/main/java/com/getit/performance/PerformanceViewRepository.java)) |
| 채팅 목록 | 60ms | 7ms | "산 방 또는 판 방"을 `OR`로 찾아 모든 방을 읽음 → 둘을 따로 찾아 합침 ([코드](backend/src/main/java/com/getit/chat/ChatQueryRepository.java)) |

20명이 동시에 검색할 때 처리량은 초당 2.6건에서 18.4건으로 늘었습니다. 고치기 전후 서버에 같은 요청 554개를 보내 응답이 모두 같은 것을 확인했습니다.

<sub>Apple M5 노트북의 Docker MySQL 8.4에서 잰 응답 시간의 중앙값(21회)입니다. 매물 10만 건(구매 가능 5만 건), 공연 조회 기록 50만 건, 채팅 메시지 40만 건은 만들어 넣은 데이터이며 운영 서버에서 잰 값이 아닙니다.</sub>

## 구조

```mermaid
flowchart LR
    U[브라우저<br/>React] -->|REST · STOMP| N[nginx]
    N --> A[Spring Boot<br/>서버 1대]
    A --> D[(MySQL 8.4)]
    A -->|결제 · 환불| T[토스페이먼츠]
    A -->|판매자 정산 · 계좌 인증| S[SSAFY 금융망]
    A -->|공연 · 정가| K[KOPIS]
    A -->|검색 조건 추출 · 티켓 사진 읽기| O[OpenAI]
```

```text
backend/    Spring Boot. 기능별 패키지(matching, payment, settlement, search …)
frontend/   React
docs/       요구사항 · API · ERD · 시퀀스. docs/README.md부터 읽으면 됩니다
deploy/     Docker Compose · nginx · Jenkins
```

## 실행하기

Java 21, Node.js 22 또는 24, Docker가 필요합니다. 외부 서비스 키는 없어도 됩니다. 키가 없으면 카드 등록, 휴대전화 인증처럼 그 서비스를 쓰는 기능만 동작하지 않습니다.

**1. 백엔드** — <http://localhost:8080>, API 문서는 `/swagger-ui.html`

```bash
cd backend
docker compose up -d
cp .env.example .env
echo "JWT_SECRET=$(openssl rand -base64 48)" >> .env
./gradlew bootRun
```

**2. 예시 데이터** — 백엔드가 뜬 뒤 저장소 루트에서, 빈 DB에 한 번만 넣습니다.

```bash
docker exec -i getit-mysql mysql --default-character-set=utf8mb4 -ugetit -pgetit getit < deploy/dev-seed/seed.sql
```

로그인: `buyer01@local.test` / `getit-demo-2026` (다른 계정은 [seed.sql](deploy/dev-seed/seed.sql)에 있습니다)

**3. 프론트엔드** — <http://localhost:5173>

```bash
cd frontend
npm ci
VITE_USE_MOCK_API=false VITE_API_BASE_URL=http://localhost:8080 npm run dev
```

`VITE_USE_MOCK_API`를 빼면 백엔드 없이 초기 시안이 뜹니다. 시안에는 실제 서비스에 없는 버튼이 남아 있습니다.

**테스트**

```bash
cd backend && ./gradlew test
```

```bash
cd frontend && npm run test
```

2026-12-17 기준 백엔드 1,133개, 프론트엔드 1,599개가 모두 통과합니다.

## 남은 한계

- **가짜 표를 미리 걸러내지 못합니다.** 티켓 사진은 입력을 돕는 데만 쓰고 진위는 확인하지 않습니다. 같은 좌석을 두 번 올려도 막지 않습니다.
- **결제 결과를 기다리는 동안 포인트를 붙잡아 두지 않습니다.** 그사이 다른 주문에 포인트를 쓰면 카드는 승인됐는데 포인트가 모자랄 수 있습니다. 대부분 자동으로 환불되지만, 관리자가 직접 확인하던 결제는 성공으로 확정하지 못하고 남습니다.
- **결제창 결제는 사고가 나면 관리자가 확인해야 합니다.** 승인 직후 서버가 꺼지면 결과를 자동으로 알아낼 방법이 없습니다. 지금 쓰는 공개 테스트 상점이 주문 조회를 지원하지 않기 때문입니다.
- **판매 중인 매물이 계속 늘면 검색은 다시 느려집니다.** 자동인하 가격은 저장하지 않으므로, 조건에 맞는 매물을 모두 읽어 현재 가격을 계산한 뒤 정렬합니다.
- **공연 취소와 양도 금지 공연을 다루는 규칙이 없습니다.**
- **이체 내역에서 찾지 못한 정산은 사람이 마무리해야 합니다.** 두 번 보내지 않으려고 자동으로 다시 보내지 않습니다. 관리자가 "보내지 않았다"고 확정한 정산을 다시 보내는 기능은 아직 없습니다.
- **백업이 같은 서버에 있습니다.** 매일, 그리고 배포 직전마다 DB와 사진을 백업하고 실제로 되살아나는지까지 확인합니다. 하지만 서버가 통째로 사라지면 백업도 함께 사라집니다. ([되돌리는 순서](deploy/backup/README.md))
- **서버를 늘릴 수 없습니다.** 채팅과 알림, 이미지 저장, 로그인 시도 제한이 서버 한 대를 전제로 합니다.
- **결제는 테스트 모드입니다.** 실제 돈이 오간 적은 없습니다.

## 팀

인프라 · AI 1명(팀장), 백엔드 2명, 프론트엔드 3명
