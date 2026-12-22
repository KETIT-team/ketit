# 자동구매 시퀀스 다이어그램

> 파생 원본: `docs/superpowers/specs/2026-08-25-getit-design.md` (§2·§9·§11·§14)
> 상위 산출물: `docs/requirements/automatic-purchase-requirements.md`(46개 AP-*), `docs/erd/getit-erd.md`(§5 상태 전이표), `docs/api/trade-api.md`(§4.3·§6.4), `docs/integrations/toss-payments-contract.md`(카드결제 경계, VERDICT: PASS), `docs/integrations/ssafy-card-payment-contract.md`(계좌 이체·1원 인증 경계, VERDICT: PASS)
> 작성일: 2026-08-26 · 이 문서는 자동구매 상호작용의 정본이며 **정확히 15개**의 다이어그램(SEQ-01 ~ SEQ-15)으로 구성된다. API 명세 §6.4의 "시퀀스" 열은 이 목록을 참조하는 조언적 값이고, 다이어그램의 범위와 내용은 이 문서가 정한다.

## 목차

- [0. 표기 규약](#0-표기-규약)
- [1. 등록과 매칭 트리거](#1-등록과-매칭-트리거)
- [2. 카드 승인 결과의 세 갈래](#2-카드-승인-결과의-세-갈래)
- [3. 보상과 동시성](#3-보상과-동시성)
- [4. 결제수단 종료와 알림](#4-결제수단-종료와-알림)
- [5. 정산과 환불](#5-정산과-환불)
- [6. 요구사항 추적](#6-요구사항-추적)

## 0. 표기 규약

### 0.1 참가자 별칭

| 별칭 | 실체 | 역할 |
|---|---|---|
| `API` | GETIT API 계층 | 인증·검증·멱등·`version` 처리 |
| `LM` | `ListingMatchingService` | 매칭 트리거 실행, 매물 행 잠금, 조건부 에이전트 선점 |
| `DB` | MySQL | 모든 상태의 유일한 원본 |
| `PO` | `PaymentOrchestrator` | 카드 승인 호출(토스페이먼츠), `provider_idempotency_key` 관리, 결과 확정, 대사 |
| `TOSS` | 토스페이먼츠 | 카드결제 외부 제공자 — 빌링키 발급·자동청구·결제승인·결제취소 |
| `FIN` | SSAFY 교육용 금융망 | 계좌 인증(1원 인증)·판매자 정산 이체 전용 외부 제공자. 카드결제 경계에는 더 이상 관여하지 않는다 |
| `OS` | `OrderService` | `order`·`settlement`·`refund` 전이 |
| `NS` | `NotificationService` | 웹 알림·대기줄 저장(트랜잭션 안), 발송은 커밋 뒤 릴레이·브로커·소비자가(`AP-NOTIFY-001`) |
| `SMS` | SMS Provider | 보조 알림 채널 |

### 0.2 트랜잭션과 외부 호출의 표기

- **파란 `rect`** = 하나의 DB 트랜잭션 경계다. 블록의 시작이 트랜잭션 시작, `commit` 메시지가 커밋이다.
- **주황 `rect`** = 외부 제공자(토스페이먼츠 또는 SSAFY 금융망) 호출 구간이며 **항상 DB 트랜잭션 밖**이다. 파란 블록 안에 외부 호출이 들어간 다이어그램은 이 문서에 없다.
- 모든 상태 전이 메시지는 **그 상태의 소유자**(ERD §5의 "주체" 열)가 발신한다. `Note`로 소유자와 외부 호출 횟수를 명시한다.
- 기관거래고유번호(`institution_tx_id`)는 SSAFY 경계(`linked_account`·`settlement`)에서만 쓰는 값이며 **요청마다 새로 채번하는 20자리 난수**다. 다이어그램에서 "새 기관거래고유번호"라고 적힌 곳은 모두 이 경계의 새 채번이다. 토스페이먼츠 경계(`payment_method`·`payment`·`refund`)는 이 컬럼 자체를 쓰지 않고, 대신 각 행의 `provider_idempotency_key`를 재시도마다 그대로 재사용한다(`docs/integrations/toss-payments-contract.md`).
- 조회 전용 호출은 두 경계가 다르다 — 토스페이먼츠 경계의 보조 대사는 `GET /v1/payments/orders/{orderId}`(또는 `GET /v1/payments/{paymentKey}`), SSAFY 경계는 `inquireTransactionHistoryList`다. 둘 다 제공자 상태를 변경하지 않으므로 반복해도 결제·이체를 만들지 않는다.

### 0.3 다이어그램 목록

| ID | 제목 | 주 요구사항 |
|---|---|---|
| SEQ-01 | 등록과 기존 매물 탐색 | AP-REG-001·002·003·008·010, AP-MATCH-003 |
| SEQ-02 | 신규 매물 즉시 매칭 | AP-MATCH-001·002·004~008, AP-PAY-001 |
| SEQ-03 | 더치 틱과 AVAILABLE 복구 스캔 | AP-MATCH-001·003·009 |
| SEQ-04 | 카드 자동결제 성공 | AP-PAY-002·003·010, AP-NOTIFY-001 |
| SEQ-05 | 명확한 카드 거절과 다음 후보 | AP-PAY-004, AP-NOTIFY-003 |
| SEQ-06 | UNKNOWN 조회 후 성공 | AP-PAY-005·006 |
| SEQ-07 | REVIEW_REQUIRED 관리자 조정 | AP-PAY-007, AP-REC-001 |
| SEQ-08 | 승인 후 DB 확정 실패와 환불 이체 보상 | AP-PAY-008, AP-ORDER-007 |
| SEQ-09 | 자동매칭·수동구매·두 서버가 한 매물 경쟁 | AP-MATCH-008, AP-PAY-009·010 |
| SEQ-10 | 두 매물이 한 에이전트 경쟁 | AP-MATCH-008, AP-TEST-001 |
| SEQ-11 | 만료와 PAYMENT_PENDING 경쟁 | AP-REC-003, AP-REG-005 |
| SEQ-12 | 자동결제 카드 해지 | AP-REG-008, AP-REG-005 |
| SEQ-13 | 대기줄 등록과 발송 실패 | AP-NOTIFY-001·002·003 |
| SEQ-14 | 구매확정·자동확정과 판매자 정산 | AP-ORDER-002·003·004·008 |
| SEQ-15 | 판매자 취소·분쟁 승소와 카드 환불 | AP-ORDER-005·006·007·008 |

---

## 1. 등록과 매칭 트리거

> SEQ-01은 자동결제 카드 등록이 토스페이먼츠 빌링키 발급 단일 호출로 끝난다는 사실과, 이어서 에이전트 등록이 즉시 기존 매물을 탐색한 뒤 응답한다는 사실을 보인다. 요구사항: AP-REG-001, AP-REG-002, AP-REG-003, AP-REG-008, AP-REG-010, AP-MATCH-001, AP-MATCH-003, AP-MATCH-004, AP-MATCH-005, AP-PAY-001.

### SEQ-01 등록과 기존 매물 탐색
```mermaid
sequenceDiagram
%% SEQ-01 등록과 기존 매물 탐색
    autonumber
    actor Buyer as 구매자
    participant API as GETIT API
    participant PM as PaymentMethodService
    participant DB as MySQL
    participant TOSS as 토스페이먼츠
    participant LM as ListingMatchingService
    participant PO as PaymentOrchestrator

    Note over Buyer,TOSS: 선행 단계 — 자동결제 카드 등록. AP-REG-008
    Buyer->>API: POST /api/payment-methods/automatic + Idempotency-Key
    API->>PM: 등록 위임. cardNo·CVC·cardPassword·customerIdentityNumber 는 저장하지 않는다
    rect rgb(226, 240, 255)
        Note over PM,DB: TX1 소유 도메인 행 커밋. billing_key 가 아직 없으므로 provider_idempotency_key 를 커밋할 자리가 먼저 필요하다
        PM->>DB: INSERT payment_method status=ACTIVE, billing_key=NULL
        PM->>DB: provider_idempotency_key 커밋(같은 트랜잭션)
        DB-->>PM: commit
    end
    rect rgb(255, 244, 229)
        Note over PM,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 빌링키 발급 단일 호출 1회. SSAFY 시절의 서비스 생성·구독 등록 2단계와 financial_operation 마커 자체가 없다
        PM->>TOSS: POST /v1/billing/authorizations/card customerKey, cardNumber, cardExpirationYear, cardExpirationMonth, cardPassword, customerIdentityNumber (Idempotency-Key = provider_idempotency_key)
        alt 명확한 성공
            TOSS-->>PM: billingKey, 마스킹 카드번호, 카드사
        else 명확한 거절
            TOSS-->>PM: 카드 정보 불일치·한도 초과 등. 문서화된 거절 코드
        else 응답 유실
            TOSS--xPM: 타임아웃. 카드 원문을 저장하지 않으므로 서버가 다시 부르지 않는다
        end
    end
    rect rgb(226, 240, 255)
        Note over PM,DB: TX2 결과 확정
        alt 성공
            PM->>DB: UPDATE payment_method SET billing_key, masked_number. 이 시점부터 에이전트가 선택 가능
        else 명확한 거절
            PM->>DB: UPDATE payment_method SET status=REVOKED. billing_key NULL 그대로 감사 흔적만 남긴다
        else 응답 유실
            PM->>DB: payment_method 는 ACTIVE·billing_key NULL 로 유지. 503 PROVIDER_RESULT_UNKNOWN. 다시 누르면 새 행·새 키로 발급
        end
        DB-->>PM: commit
    end
    Note over PM,DB: 같은 카드를 다시 등록하면 새 빌링키를 가진 결제수단이 하나 더 생긴다. GETIT 은 카드번호를 저장하지 않으므로 동일 카드 중복을 탐지하지 않으며 탐지할 필요도 없다
    API-->>Buyer: 201 Created status=ACTIVE

    Note over Buyer,PO: 본 흐름 — 에이전트 등록과 기존 매물 즉시 탐색
    Buyer->>API: POST /api/automatic-purchases + Idempotency-Key
    API->>DB: SELECT payment_method WHERE user_id=본인 AND status=ACTIVE AND billing_key IS NOT NULL AND revocation_requested_at IS NULL
    DB-->>API: 소유·상태 검증 통과
    Note right of API: AP-REG-001 필수 5종 검증. AP-REG-002 카드 한도 조회 0회. AP-REG-003 expires_at 은 now+24h 이내이며 마지막 회차 시작시각 이전
    rect rgb(226, 240, 255)
        Note over API,DB: 에이전트 생성 트랜잭션. 상태 소유자 = 구매자 API. 외부 호출 0회
        API->>DB: SELECT user WHERE id=본인 FOR UPDATE — 트랜잭션 첫 문장. 같은 회원의 등록·재생성이 여기서 줄을 선다. AP-REG-010
        API->>DB: SELECT COUNT(*) agent WHERE user_id=본인 AND performance_id AND status IN (ACTIVE, PAYMENT_PENDING)
        Note right of API: 1 이상이면 409 AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE 로 롤백하고 아무것도 만들지 않는다
        API->>DB: INSERT agent status=ACTIVE, version=0, created_at=now
        DB-->>API: commit
    end
    API->>LM: 트랜잭션 반환 뒤(커넥션 반납 뒤) 에이전트 활성화 트리거. afterCommit은 커넥션을 쥔 채 불리므로 쓰지 않는다. AP-MATCH-001
    LM->>DB: SQL 프리필터 — 같은 공연, 선택 회차, 정확히 일치하는 매수, max_unit_price 이상 조건, agent ACTIVE, listing AVAILABLE
    DB-->>LM: 후보 매물 전부를 listing.created_at, listing.id 순으로 반환. AP-MATCH-003
    LM->>LM: 잠그지 않고 상세 매칭. 맞지 않는 매물은 잠그지 않고 건너뛴다
    loop 맞는 후보 매물마다 건별 트랜잭션
        rect rgb(226, 240, 255)
            Note over LM,DB: 선점 트랜잭션. 매물 행 잠금이 조건부 에이전트 선점보다 앞선다
            LM->>DB: SELECT listing FOR UPDATE
            alt listing 이 AVAILABLE 이 아님
                LM->>LM: 첫 줄에서 종료. 매물별 매칭 함수는 멱등
            else AVAILABLE
                LM->>DB: 이 매물에서 에이전트 우선순위 재적용 — agent.created_at, agent.id
                LM->>LM: 상세 매칭 — 좌석유형·좌석등급, 층, 앞번호 상한, 판매자 표기 연석, 거래방식 교집합, 판매자 평점
                LM->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:agentId AND status=ACTIVE AND version=읽은 값
                alt 영향 행 0
                    LM->>LM: 이미 다른 매물에 선점됨. 후보 건너뜀
                else 영향 행 1
                    LM->>DB: listing AVAILABLE → PAYMENT_PENDING, payment REQUESTED 생성, 단가·매수·거래방식·배송비·총액 스냅샷
                    DB-->>LM: commit
                end
            end
        end
    end
    opt 선점이 성립한 경우. 누가 샀든 탐색은 여기서 끝난다
        LM->>PO: 카드 승인 위임. 상세 흐름은 SEQ-04
        PO-->>LM: 확정 결과 또는 대사 대기
    end
    LM-->>API: 즉시 탐색 종료
    API-->>Buyer: 201 Created. 미체결이면 ACTIVE, 확정되었으면 DONE 또는 PAYMENT_FAILED, 제공자 대사가 필요하면 PAYMENT_PENDING
```

확정 사항

- 트랜잭션 경계는 네 개다. 결제수단 행(+ `provider_idempotency_key` 커밋), 결제수단 결과 확정, 에이전트 생성이 각각 독립 트랜잭션이며 선점은 매물마다 별도 트랜잭션이다. `financial_operation` 마커도 자식 조회 작업도 없다 — 토스페이먼츠 빌링키 발급이 단일 호출이기 때문이다(`docs/integrations/toss-payments-contract.md`).
- 등록은 **단일 호출**이다. `POST /v1/billing/authorizations/card` 하나가 카드 검증과 빌링키 발급을 동시에 끝낸다. SSAFY 시절의 "서비스 생성 → 구독 등록" 2단계 복합 작업, 그 조회 기반 복구, `financial_operation` 마커는 모두 없어졌다.
- 외부 호출 횟수: 빌링키 발급 1회. 유실 시에도 같은 `provider_idempotency_key`로 재시도하는 것이 전부이므로 추가 조회 호출이 없다. 에이전트 등록 자체의 제공자 호출은 **0회**다.
- 상태 소유자: `payment_method`는 결제수단 등록 서비스, `agent`의 `(신규) → ACTIVE`는 구매자 API, `ACTIVE → PAYMENT_PENDING`과 `listing AVAILABLE → PAYMENT_PENDING`은 매칭 서비스, `payment (신규) → REQUESTED`도 매칭 서비스다.
- 등록 응답은 즉시 탐색이 끝난 뒤 반환한다. 체결이 일어났으면 해소된 에이전트 상태를 싣고, 제공자 대사가 필요한 경우에만 `PAYMENT_PENDING`을 싣는다.

> SEQ-02는 매물 등록·수정이 **자기 트랜잭션 안에서** 매물 행 잠금을 이미 보유한 채 매칭을 실행한다는 사실과 상세 매칭 규칙 전부를 보인다. 요구사항: AP-MATCH-001, AP-MATCH-002, AP-MATCH-004, AP-MATCH-005, AP-MATCH-006, AP-MATCH-007, AP-MATCH-008, AP-PAY-001.

### SEQ-02 신규 매물 즉시 매칭
```mermaid
sequenceDiagram
%% SEQ-02 신규 매물 즉시 매칭
    autonumber
    actor Seller as 판매자
    participant API as GETIT API
    participant LS as ListingService
    participant LM as ListingMatchingService
    participant DB as MySQL
    participant PO as PaymentOrchestrator

    Seller->>API: 매물 등록 또는 수정 요청
    API->>LS: 등록·수정 위임
    rect rgb(226, 240, 255)
        Note over LS,PO: 매물 등록·수정 트랜잭션. 이 트랜잭션이 매물 행 잠금을 보유한 채 매칭까지 실행한다. AP-MATCH-008
        LS->>DB: INSERT 또는 UPDATE listing status=AVAILABLE
        LS->>DB: SELECT listing FOR UPDATE
        DB-->>LS: 매물 행 잠금 획득
        LS->>LM: 매물 트리거 매칭 실행. 같은 트랜잭션·같은 잠금
        LM->>DB: SQL 프리필터 — 같은 공연, 선택 회차, 정확히 일치하는 매수, max_unit_price 이상, agent ACTIVE, listing AVAILABLE
        DB-->>LM: 후보 에이전트 번호 전부를 agent.created_at, agent.id 순으로 반환. 조건은 묶음으로 나눠 읽는다. AP-MATCH-002
        loop 후보 에이전트 우선순위 순
            LM->>LM: 상세 매칭 — 좌석유형·좌석등급, 층, 앞번호 상한, 연석, 거래방식 교집합, 판매자 평점
            Note right of LM: AP-MATCH-006 구매자 NULL 과 빈 배열은 제한 없음. 매칭에 필요한 판매자 값이 없으면 불일치
            Note right of LM: AP-MATCH-005 연석은 RESERVED 2매 이상에서 seller_attested_adjacent=true 만 후보. 좌석번호의 산술적 연속성은 요구하지 않는다
            Note right of LM: AP-MATCH-007 매수가 정확히 같지 않으면 후보에서 제외한다. 부분 구매는 없다
            alt 상세 매칭 불일치
                LM->>LM: 다음 후보로
            else 일치
                LM->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:agentId AND status=ACTIVE AND version=읽은 값
                alt 영향 행 0
                    LM->>LM: 다른 매물이 먼저 선점. 다음 후보로
                else 영향 행 1
                    LM->>LM: 거래방식 교집합에서 PIN → ONSITE → SHIPPING → OTHER 순서로 하나 확정. SHIPPING 이면 배송비 3000원 아니면 0원
                    LM->>DB: listing PAYMENT_PENDING, payment REQUESTED 생성, 단가·매수·거래방식·배송비·총액 스냅샷. AP-PAY-001
                end
            end
        end
        DB-->>LS: commit. 매물 행 잠금 해제
    end
    alt 선점 성립
        LM->>PO: 선점 트랜잭션 커밋 뒤 카드 승인 위임. SEQ-04
        PO-->>LM: 결과 확정
    else 후보 전원 탈락
        LM->>LM: listing 은 AVAILABLE 유지. 다음 트리거나 복구 스캔에서 재시도
        Note over LM,DB: 밀린 후보 에이전트에게는 알림을 보내지 않는다
    end
    API-->>Seller: 매물 등록·수정 응답
```

확정 사항

- 트랜잭션 경계는 하나다. 매물 등록·수정과 매칭·선점이 같은 트랜잭션에서 같은 매물 행 잠금 아래 실행되므로 **이 경쟁에서 자동 매칭이 항상 먼저 잠금을 보유한다**(AP-MATCH-008).
- 외부 호출 횟수: 이 트랜잭션 안 **0회**. 카드 승인은 커밋 이후 SEQ-04에서 정확히 1회다.
- 상태 소유자: `listing (신규) → AVAILABLE`은 매물 등록 서비스, `listing AVAILABLE → PAYMENT_PENDING`과 `agent ACTIVE → PAYMENT_PENDING`, `payment (신규) → REQUESTED`는 매칭 서비스다.

> SEQ-03은 이벤트가 아니라 시간이 촉발하는 두 트리거, 즉 1분 더치 틱과 AVAILABLE 매물 복구 스캔이 겹쳐 실행돼도 중복 체결이 없음을 보인다. 요구사항: AP-MATCH-001, AP-MATCH-003, AP-MATCH-009, AP-REC-002.

### SEQ-03 더치 틱과 AVAILABLE 복구 스캔
```mermaid
sequenceDiagram
%% SEQ-03 더치 틱과 AVAILABLE 복구 스캔
    autonumber
    participant DT as DutchTickScheduler
    participant RS as AvailableRecoveryScanner
    participant LM as ListingMatchingService
    participant DB as MySQL
    participant PO as PaymentOrchestrator

    par 더치 틱 — 5초 고정 지연
        DT->>DB: 최근 10초 안에 하락 경계를 넘은 AVAILABLE 더치 매물 조회
        DB-->>DT: 대상 매물 0~2건
        loop 매물마다 건별 트랜잭션
            DT->>LM: onListingAvailable 매물 트리거 매칭
        end
    and AVAILABLE 복구 스캔 — 주기 실행
        RS->>DB: ACTIVE 에이전트와 AVAILABLE 매물이 SQL 프리필터로 이어지는 공연 조회. AP-MATCH-004
        loop 공연마다
            RS->>DB: 그 공연의 AVAILABLE 매물 전부를 listing.created_at, listing.id 순으로 조회. 잠그지 않는다. AP-MATCH-003
            RS->>DB: 그 공연의 ACTIVE 에이전트를 agent.created_at, agent.id 순으로 조회
            RS->>RS: 상세 매칭으로 맞는 에이전트가 있는 매물만 고른다
            loop 고른 매물마다 건별 트랜잭션
                RS->>LM: onListingAvailable 매물 트리거 매칭
            end
        end
    end

    rect rgb(226, 240, 255)
        Note over LM,DB: 매물 1건 선점 트랜잭션. 두 트리거가 같은 매물에 겹쳐 도착해도 같은 경로를 지난다
        LM->>DB: SELECT listing FOR UPDATE
        alt listing 이 AVAILABLE 이 아님
            LM->>LM: 첫 줄에서 종료. 멱등이므로 중복 주문이 생기지 않는다
        else AVAILABLE
            LM->>LM: 더치 단가 계산 — max 최저가와 시작가에서 하락폭 곱하기 경과 구간 수를 뺀 값. 체결 시각 계산. AP-MATCH-009
            Note right of LM: 계산값은 DB 에 갱신하지 않고 가격 이력 테이블도 두지 않는다
            LM->>DB: 후보 에이전트를 agent.created_at, agent.id 순으로 조회
            LM->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:agentId AND status=ACTIVE AND version=읽은 값
            alt 영향 행 1
                LM->>DB: listing PAYMENT_PENDING, payment REQUESTED, 계산된 단가를 payment.unit_price 로 스냅샷. order.price 는 결과 트랜잭션에서 이 값을 복사한다
                DB-->>LM: commit
            else 영향 행 0
                LM->>LM: 후보 건너뜀
            end
        end
    end
    opt 선점 성립
        LM->>PO: 카드 승인 위임. 스냅샷 총액으로 1회. SEQ-04
    end
    Note over DT,DB: 겹친 두 트리거 중 늦게 도착한 쪽은 매물 행 잠금 뒤 상태 확인에서 종료한다. ux_order_listing 이 마지막 방어선이다
    Note over RS,DB: 마지막 실행 시각과 이벤트 큐는 저장하지 않는다. 서버 중단 구간은 다음 스캔이 메꾼다. AP-REC-002
```

확정 사항

- 트랜잭션 경계: 매물 1건당 하나다. 스케줄러 조회는 트랜잭션 밖의 읽기다.
- 외부 호출 횟수: 스케줄링과 매칭 자체는 **0회**. 체결된 매물에 한해 카드 승인 1회.
- 상태 소유자: `listing`·`agent`·`payment`의 전이는 모두 매칭 서비스다. 더치 단가는 체결 시각의 계산값을 선점 트랜잭션에서 `payment.unit_price`에 스냅샷하고, 결과 트랜잭션에서 주문을 만들 때 그 값을 `order.price`로 복사한다. 이후의 추가 하락은 확정 금액을 바꾸지 않는다.

---

## 2. 카드 승인 결과의 세 갈래

> SEQ-04는 선점 커밋 이후 소유 행에 `provider_idempotency_key`·`provider_order_id`를 커밋하고, 정확히 한 번의 빌링 승인 호출을 발행하며, 그 응답으로 네 상태를 한 트랜잭션에 원자적으로 기록하는 확정 경로를 보인다. 토스페이먼츠의 빌링 승인(`POST /v1/billing/{billingKey}`)은 응답이 그 자리에서 결과를 확정하므로 SSAFY 시절의 사전 이력 건수 스냅샷·`financial_operation` 마커·조회 자식 작업이 전부 없어진다(`docs/integrations/toss-payments-contract.md`). 요구사항: AP-PAY-001, AP-PAY-002, AP-PAY-003, AP-PAY-010, AP-NOTIFY-001, AP-ORDER-001.

### SEQ-04 카드 자동결제 성공
```mermaid
sequenceDiagram
%% SEQ-04 카드 자동결제 성공
    autonumber
    participant LM as ListingMatchingService
    participant DB as MySQL
    participant PO as PaymentOrchestrator
    participant TOSS as 토스페이먼츠
    participant OS as OrderService
    participant NS as NotificationService
    participant SMS as SMS Provider

    rect rgb(226, 240, 255)
        Note over LM,DB: 선점 트랜잭션. SEQ-02 에서 커밋된 상태를 전제한다
        LM->>DB: listing PAYMENT_PENDING, agent PAYMENT_PENDING, payment REQUESTED, 금액 스냅샷 4종
        DB-->>LM: commit
    end
    LM->>PO: 승인 위임. payment_method.billing_key 와 스냅샷 총액 전달

    PO->>DB: 같은 결제수단에 REQUESTED 또는 UNKNOWN 선행 결제가 있는지 확인. 나보다 늦게 만든 미발행 에이전트 결제는 세지 않는다
    DB-->>PO: 없음. 직렬화 불변식 충족. AP-PAY-002
    Note over PO,DB: 선행 결제가 있어 승인을 미룬 건은 payment REQUESTED 이고 provider_idempotency_key 는 아직 커밋되지 않은 채로 남는다. 지연 승인 재개 스케줄러가 ix_payment_recovery 로 그 집합을 스캔해 선행 결제가 해소된 순간 이 지점부터 다시 진행한다. API 6.2
    rect rgb(226, 240, 255)
        Note over PO,DB: TX1 선점 트랜잭션에서 이미 커밋된 payment 행에 provider_idempotency_key·provider_order_id 를 커밋한다. 이 커밋 직후에만 승인을 발행한다
        PO->>DB: payment 에 provider_idempotency_key, provider_order_id 기록
        DB-->>PO: commit
    end
    rect rgb(255, 244, 229)
        Note over PO,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 빌링 승인 mutation 정확히 1회
        PO->>TOSS: POST /v1/billing/{billingKey} customerKey, amount=스냅샷 총액, orderId=provider_order_id, orderName (Idempotency-Key = provider_idempotency_key)
        TOSS-->>PO: paymentKey, status=DONE, approvedAt, totalAmount. 응답이 그 자리에서 승인 결과를 확정한다
    end
    rect rgb(226, 240, 255)
        Note over PO,NS: 결과 트랜잭션. 네 상태를 원자적으로 기록한다. AP-PAY-003
        PO->>DB: payment REQUESTED → SUCCEEDED, provider_payment_key 기록
        PO->>OS: 주문 확정 요청
        OS->>DB: order 생성 status=PAID. ux_order_payment·ux_order_listing·ux_order_agent 통과
        PO->>DB: listing PAYMENT_PENDING → SOLD
        PO->>DB: agent PAYMENT_PENDING → DONE
        PO->>NS: 구매자 체결 알림과 판매자 판매 알림 저장 요청. AP-NOTIFY-004
        NS->>DB: INSERT notification 2건(구매자·판매자). 제공자 원문·카드번호·CVC·빌링키를 넣지 않는다
        NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). AP-NOTIFY-001
        DB-->>PO: commit
    end
    Note over NS,SMS: 발송은 이 트랜잭션 밖, 커밋 뒤 릴레이가 대기줄을 브로커로 옮기고 소비자가 한다. AP-NOTIFY-001
    Note over PO,SMS: 카드 승인금은 구매확정 또는 자동확정 전까지 논리적 에스크로로 보유하며 판매자에게 정산하지 않는다. AP-ORDER-001
```

확정 사항

- 트랜잭션 경계는 세 개다. 선점, 마커 커밋(`provider_idempotency_key`·`provider_order_id`), 결과 확정. **외부 호출은 트랜잭션 밖이며 정확히 한 건**이다. `financial_operation`도 자식 조회 작업도 없다.
- 외부 호출 횟수: 빌링 승인 1회. 재승인 0회. 토스페이먼츠 응답이 승인 결과를 그 자리에서 확정하므로 SSAFY 시절의 사전 이력 조회가 필요 없다. 웹 푸시·SMS 발송은 이 트랜잭션 밖, 릴레이와 소비자가 커밋 뒤에 한다(AP-NOTIFY-001).
- 상태 소유자: `payment REQUESTED → SUCCEEDED`, `listing PAYMENT_PENDING → SOLD`, `agent PAYMENT_PENDING → DONE`은 결제 결과 서비스, `order (신규) → PAID`는 `OrderService`다.

> SEQ-05는 제공자의 명확한 거절이 에이전트를 종결시키고 매물을 즉시 재공개해 다음 후보로 넘어가는 경로를 보인다. 요구사항: AP-PAY-004, AP-MATCH-002, AP-NOTIFY-003, AP-REG-007.

### SEQ-05 명확한 카드 거절과 다음 후보
```mermaid
sequenceDiagram
%% SEQ-05 명확한 카드 거절과 다음 후보
    autonumber
    participant PO as PaymentOrchestrator
    participant DB as MySQL
    participant TOSS as 토스페이먼츠
    participant LM as ListingMatchingService
    participant NS as NotificationService
    participant SMS as SMS Provider

    rect rgb(226, 240, 255)
        Note over PO,DB: 마커 커밋 트랜잭션. 에이전트 A 의 선점은 이미 커밋되어 있다
        PO->>DB: payment 에 provider_idempotency_key·provider_order_id 커밋
        DB-->>PO: commit
    end
    rect rgb(255, 244, 229)
        Note over PO,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 빌링 승인 1회
        PO->>TOSS: POST /v1/billing/{billingKey} customerKey, amount, orderId, orderName (Idempotency-Key = provider_idempotency_key)
        TOSS-->>PO: 한도 초과 등. 문서화된 업무 거절 코드이므로 명확한 거절. API 4.3 분류표
    end
    rect rgb(226, 240, 255)
        Note over PO,NS: 결과 트랜잭션. 세 상태를 원자적으로 기록한다. AP-PAY-004
        PO->>DB: payment REQUESTED → FAILED
        PO->>DB: listing PAYMENT_PENDING → AVAILABLE
        PO->>DB: agent A PAYMENT_PENDING → PAYMENT_FAILED
        PO->>NS: 실패 알림 저장 요청
        NS->>DB: INSERT notification. 상태와 다음 행동만 담고 제공자 코드는 노출하지 않는다. AP-NOTIFY-003
        NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). 같은 조건 재등록 안내. AP-NOTIFY-001
        DB-->>PO: commit
    end
    Note over NS,SMS: 발송은 이 트랜잭션 밖, 커밋 뒤 릴레이가 대기줄을 브로커로 옮기고 소비자가 한다. AP-NOTIFY-001
    Note over PO,TOSS: 다른 카드로 차례차례 승인하지 않는다. 재시도는 AP-REG-007 의 사용자 호출 재생성뿐이다

    PO->>LM: 커밋 이후 다음 후보 매칭 실행
    rect rgb(226, 240, 255)
        Note over LM,DB: 다음 후보 선점 트랜잭션
        LM->>DB: SELECT listing FOR UPDATE. 상태 AVAILABLE 확인
        LM->>DB: 후보 에이전트를 agent.created_at, agent.id 순으로 조회. AP-MATCH-002
        LM->>DB: UPDATE agent B SET status=PAYMENT_PENDING, version+1 WHERE id=:B AND status=ACTIVE AND version=읽은 값
        LM->>DB: listing PAYMENT_PENDING, payment REQUESTED 신규 1건
        DB-->>LM: commit
    end
    LM->>PO: 에이전트 B 승인 위임. 새 provider_idempotency_key 로 승인 1회
    Note over LM,SMS: 밀린 후보에게는 알림을 보내지 않는다. 실패한 에이전트 A 에게만 실패 알림 1건
```

확정 사항

- 트랜잭션 경계는 세 개다. 마커, 결과 확정, 다음 후보 선점.
- 외부 호출 횟수: 에이전트 A 승인 1회 실패, 같은 카드·다른 카드 재시도 0회. 웹 푸시·SMS 발송은 이 트랜잭션 밖, 릴레이와 소비자가 커밋 뒤에 한다(AP-NOTIFY-001). 에이전트 B는 별도의 새 마커로 승인 1회.
- 상태 소유자: 세 전이 모두 결제 결과 서비스이며 `agent`는 `PAYMENT_FAILED`로 종결해 다시 나가는 전이가 없다.

> SEQ-06은 자동구매 타임아웃 뒤 `UNKNOWN`을 남기고 같은 `provider_idempotency_key`로 재전송해 성공을 확정하는 흐름이다(AP-PAY-005·AP-PAY-006·AP-PAY-003·AP-PAY-010). 수동구매·가격제안 결제에서 승인 응답이 불명확하면 관리자 확인으로 넘긴다. 승인 발행 후 결과를 기록하기 전에 프로세스가 중단된 건은 재기동 뒤 주문 조회로만 대사한다(ESCROW-BUY-005).

### SEQ-06 UNKNOWN 조회 후 성공
```mermaid
sequenceDiagram
%% SEQ-06 UNKNOWN 조회 후 성공
    autonumber
    participant PO as PaymentOrchestrator
    participant DB as MySQL
    participant TOSS as 토스페이먼츠
    participant RC as ReconciliationScheduler
    participant OS as OrderService
    participant NS as NotificationService
    participant SMS as SMS Provider

    rect rgb(255, 244, 229)
        Note over PO,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 빌링 승인 1회
        PO->>TOSS: POST /v1/billing/{billingKey} customerKey, amount, orderId, orderName (Idempotency-Key = provider_idempotency_key)
        TOSS--xPO: 타임아웃. 응답 유실 또는 형식 오류
    end
    rect rgb(226, 240, 255)
        Note over PO,DB: 결과 트랜잭션. 실패가 아니라 미확정으로 기록한다. AP-PAY-005
        PO->>DB: payment REQUESTED → UNKNOWN, unknown_since=now
        Note right of DB: listing 과 agent 는 PAYMENT_PENDING 을 유지한다. 매물을 다시 판매하지 않는다
        DB-->>PO: commit
    end
    Note over PO,NS: 확정 전에는 알림을 보내지 않는다

    Note over RC,TOSS: 유실 복구는 조회 기반 대사가 아니라 같은 요청의 재생이다. 고정 폴링 일정은 없다. AP-PAY-006
    rect rgb(255, 244, 229)
        Note over RC,TOSS: 외부 호출 구간 — 1차 수단. 같은 provider_idempotency_key 를 Idempotency-Key 헤더에 그대로 실어 즉시 재시도한다
        RC->>TOSS: POST /v1/billing/{billingKey} 동일 payload (Idempotency-Key = 동일 provider_idempotency_key)
        TOSS-->>RC: 저장된 원 응답을 그대로 재생. paymentKey, status=DONE. 두 번째 승인은 발생하지 않는다
    end
    alt 재시도로 판별됨
        RC->>RC: 재생된 원 응답으로 성공 확정
    else 그래도 판별 불가이거나 다시 보낼 수단이 없는 위젯 결제
        rect rgb(255, 244, 229)
            Note over RC,TOSS: 외부 호출 구간 — 2차 수단. 조회 전용이며 반복해도 결제를 만들지 않는다
            RC->>TOSS: GET /v1/payments/orders/{provider_order_id}
            TOSS-->>RC: 결제 상태 조회 결과
        end
        RC->>RC: DONE 이면 성공, ABORTED·EXPIRED·없음이면 실패로 확정. 그래도 안 되면 SEQ-07 로 REVIEW_REQUIRED 즉시 전환
    end
    rect rgb(226, 240, 255)
        Note over RC,NS: 확정 트랜잭션. 결과는 AP-PAY-003 과 완전히 동일하다
        RC->>DB: payment UNKNOWN → SUCCEEDED, provider_payment_key 기록
        RC->>OS: 주문 확정 요청
        OS->>DB: order 생성 status=PAID
        RC->>DB: listing PAYMENT_PENDING → SOLD
        RC->>DB: agent PAYMENT_PENDING → DONE
        RC->>NS: 구매자 체결 알림과 판매자 판매 알림 저장. AP-NOTIFY-004
        NS->>DB: INSERT notification 2건(구매자·판매자)
        NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). AP-NOTIFY-001
        DB-->>RC: commit
    end
    Note over NS,SMS: 발송은 이 트랜잭션 밖, 커밋 뒤 릴레이가 대기줄을 브로커로 옮기고 소비자가 한다. AP-NOTIFY-001
```

확정 사항

- 트랜잭션 경계: 결과 기록, 확정 트랜잭션. 재시도·조회 호출은 전부 트랜잭션 밖이다. `financial_operation`도 자식 조회 작업도 없다.
- 외부 호출 횟수: 최초 승인 1회, `Idempotency-Key` 재시도 1회(1차 수단), 그래도 판별 안 되면 `GET /v1/payments/orders/{provider_order_id}` 조회 1회(2차 수단). 두 번째 승인은 토스페이먼츠 자체의 멱등 보장으로 발생하지 않는다. 웹 푸시·SMS 발송은 이 트랜잭션 밖, 릴레이와 소비자가 커밋 뒤에 한다(AP-NOTIFY-001).
- 상태 소유자: `payment REQUESTED → UNKNOWN`은 결제 결과 서비스, `UNKNOWN → SUCCEEDED`는 대사 스케줄러다.

> SEQ-07은 `Idempotency-Key` 재시도와 주문 조회로도 판별하지 못한 자동구매 결제를 즉시 `REVIEW_REQUIRED`로 옮기는 흐름이다. 매물·에이전트는 `PAYMENT_PENDING`에 머물며 관리자가 정상 성공·실패 전이로 해소한다(AP-PAY-007·AP-REC-001·AP-NOTIFY-003·AP-PAY-004). 수동구매·가격제안 결제의 미확정 처리는 ESCROW-BUY-005를 따른다.

### SEQ-07 REVIEW_REQUIRED 관리자 조정
```mermaid
sequenceDiagram
%% SEQ-07 REVIEW_REQUIRED 관리자 조정
    autonumber
    participant RC as ReconciliationScheduler
    participant TOSS as 토스페이먼츠
    participant DB as MySQL
    actor Admin as 관리자
    participant API as GETIT API
    participant OS as OrderService
    participant LM as ListingMatchingService
    participant NS as NotificationService
    participant SMS as SMS Provider

    Note over RC,TOSS: SEQ-06 의 1차·2차 복구 수단(같은 Idempotency-Key 재시도, GET 주문 조회)으로도 판별이 안 된 극히 드문 경우만 여기 도달한다
    rect rgb(226, 240, 255)
        Note over RC,NS: 보류 트랜잭션. 판별 실패가 확인되는 즉시 전이하며 상태가 바뀌는 것은 payment 하나뿐이다. AP-PAY-007
        RC->>DB: payment UNKNOWN → REVIEW_REQUIRED
        Note right of DB: listing 과 agent 는 PAYMENT_PENDING 유지. 새 provider_idempotency_key 로도 재승인하지 않는다
        RC->>NS: 확인 대기 알림 저장. 관리자 확인 중이라는 안내만 담는다
        NS->>DB: INSERT notification
        NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). AP-NOTIFY-001
        DB-->>RC: commit
    end
    Note over NS,SMS: 발송은 이 트랜잭션 밖, 커밋 뒤 릴레이가 대기줄을 브로커로 옮기고 소비자가 한다. AP-NOTIFY-001

    Admin->>API: GET /api/admin/payments/review-required
    API-->>Admin: 목록. operationRef 없이 payment 자신의 provider_order_id·provider_idempotency_key 기준으로 표시한다
    opt 추가 근거가 필요한 경우
        rect rgb(255, 244, 229)
            Note over API,TOSS: 근거 조회만. 승인 재호출 0회
            API->>TOSS: GET /v1/payments/orders/{provider_order_id}
            TOSS-->>API: 결제 상태 근거
        end
    end
    Admin->>API: POST /api/admin/payments/33012/reconcile with listingVersion, outcome, note
    alt outcome 이 SUCCEEDED
        rect rgb(226, 240, 255)
            Note over API,NS: 확정 트랜잭션. AP-PAY-003 과 동일한 결과
            API->>DB: payment REVIEW_REQUIRED → SUCCEEDED
            API->>DB: INSERT admin_reconciliation_audit(관리자, 대상, 결과, 근거). AP-REC-001
            API->>OS: 주문 확정 요청
            OS->>DB: order 생성 status=PAID
            API->>DB: listing PAYMENT_PENDING → SOLD
            API->>DB: agent PAYMENT_PENDING → DONE
            API->>NS: 확정 알림 저장
            NS->>DB: INSERT notification
            NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). AP-NOTIFY-001
            DB-->>API: commit
        end
    else outcome 이 FAILED
        rect rgb(226, 240, 255)
            Note over API,NS: 확정 트랜잭션. AP-PAY-004 와 동일한 결과
            API->>DB: payment REVIEW_REQUIRED → FAILED
            API->>DB: INSERT admin_reconciliation_audit(관리자, 대상, 결과, 근거). AP-REC-001
            API->>DB: listing PAYMENT_PENDING → AVAILABLE
            API->>DB: agent PAYMENT_PENDING → PAYMENT_FAILED
            API->>NS: 실패 알림 저장
            NS->>DB: INSERT notification
            NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). AP-NOTIFY-001
            DB-->>API: commit
        end
        API->>LM: 커밋 이후 그 매물에 대한 다음 후보 매칭 실행
    end
    Note over NS,SMS: 발송은 이 트랜잭션 밖, 커밋 뒤 릴레이가 대기줄을 브로커로 옮기고 소비자가 한다. AP-NOTIFY-001
    API-->>Admin: 200 OK. 관리자 전용 상태를 새로 만들지 않는다. AP-REC-001
```

확정 사항

- 트랜잭션 경계: 보류 트랜잭션과 관리자 확정 트랜잭션. 조회는 모두 트랜잭션 밖이다. `financial_operation`은 이 경로에 관여하지 않는다.
- 외부 호출 횟수: 관리자 근거 조회 최대 1회, 승인 **0회**. 웹 푸시·SMS 발송은 이 트랜잭션 밖, 릴레이와 소비자가 커밋 뒤에 한다(AP-NOTIFY-001). 이 경로는 토스페이먼츠의 멱등 보장 덕에 극히 드물게만 발생한다(AP-PAY-007).
- 상태 소유자: `payment UNKNOWN → REVIEW_REQUIRED`는 대사 스케줄러, `REVIEW_REQUIRED → SUCCEEDED|FAILED`와 그에 딸린 `listing`·`agent` 전이는 관리자다.

---

## 3. 보상과 동시성

> SEQ-08은 승인이 성공한 뒤 로컬 확정이 끝내 실패했을 때, **계좌 환불 이체가 아니라 카드 취소**로 상쇄하는 보상 경로를 보인다. 원 결제의 `paymentKey`(`payment.provider_payment_key`)만으로 취소가 되므로 `linked_account` 바인딩·1원 인증 대기 자체가 없다(`docs/integrations/toss-payments-contract.md`). 요구사항: AP-PAY-008, AP-ORDER-007, AP-ORDER-008, AP-REC-002, AP-NOTIFY-001.

### SEQ-08 승인 후 DB 확정 실패와 카드 취소 보상
```mermaid
sequenceDiagram
%% SEQ-08 승인 후 DB 확정 실패와 카드 취소 보상
    autonumber
    participant PO as PaymentOrchestrator
    participant TOSS as 토스페이먼츠
    participant DB as MySQL
    participant RV as ApprovalRecoveryService
    participant OS as OrderService
    participant NS as NotificationService

    rect rgb(255, 244, 229)
        Note over PO,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 빌링 승인 1회
        PO->>TOSS: POST /v1/billing/{billingKey} customerKey, amount, orderId, orderName (Idempotency-Key = provider_idempotency_key)
        TOSS-->>PO: paymentKey, status=DONE. 명확한 성공
    end
    rect rgb(226, 240, 255)
        Note over PO,DB: 결과 트랜잭션 시도. 커밋 실패
        PO->>DB: payment SUCCEEDED, provider_payment_key 기록, order PAID, listing SOLD, agent DONE
        DB--xPO: 커밋 실패. 전체 롤백
    end
    Note over PO,DB: 승인은 이미 성공했으므로 재승인은 어떤 경우에도 하지 않는다. paymentKey 는 이미 응답으로 확보했으므로 취소 대상 식별자 부재 문제가 없다

    PO->>RV: 확정 실패 감지. 복구 작업 인계
    loop 확정 재시도. 외부 호출 0회
        RV->>DB: 같은 네 상태를 다시 원자적으로 기록 시도
        alt 재시도 성공
            DB-->>RV: commit. AP-PAY-003 과 동일한 결과로 종료
        else 계속 실패
            RV->>RV: 다음 재시도
        end
    end

    Note over RV,TOSS: 끝내 완성할 수 없을 때만 카드 취소 보상으로 넘어간다
    rect rgb(226, 240, 255)
        Note over RV,DB: 보상 환불 생성 트랜잭션. provider_idempotency_key 를 이 트랜잭션에서 커밋한다
        RV->>DB: INSERT refund status=REQUESTED, order_id=NULL, payment_id=원 결제 참조, cause=APPROVAL_COMPENSATION, amount=payment.total_amount, provider_idempotency_key 커밋
        DB-->>RV: commit
    end
    rect rgb(255, 244, 229)
        Note over RV,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 카드 취소 1회. 구매자의 계좌 연결 여부와 무관하게 즉시 실행한다
        RV->>TOSS: POST /v1/payments/{paymentKey}/cancel cancelReason (Idempotency-Key = provider_idempotency_key)
        TOSS-->>RV: cancels[].transactionKey
    end
    rect rgb(226, 240, 255)
        Note over RV,NS: 상쇄 트랜잭션. 세 상태를 원자적으로 기록한다
        RV->>DB: refund REQUESTED → SUCCEEDED, provider_cancel_key 기록
        RV->>DB: payment SUCCEEDED → CANCELLED. 카드 취소로 결제가 상쇄되었다는 뜻이다
        RV->>DB: listing PAYMENT_PENDING → AVAILABLE. 매물 재공개
        RV->>DB: agent PAYMENT_PENDING → PAYMENT_FAILED. 이 전이가 없으면 에이전트가 영원히 PAYMENT_PENDING 에 갇히고 지연 해지도 끝나지 않는다. ERD 5.2
        RV->>OS: 주문은 처음부터 만들어지지 않았다. order 0건
        RV->>NS: 보상 환불 알림 저장
        DB-->>RV: commit
    end
    opt 취소 응답 유실
        rect rgb(226, 240, 255)
            Note over RV,DB: 미확정 기록 트랜잭션. 두 번째 취소를 발행하지 않는다
            RV->>DB: refund REQUESTED → UNKNOWN
            DB-->>RV: commit
        end
        rect rgb(255, 244, 229)
            Note over RV,TOSS: 외부 호출 구간 — 1차 수단. 같은 provider_idempotency_key 로 재시도해 원 응답을 재생받는다
            RV->>TOSS: POST /v1/payments/{paymentKey}/cancel 재시도 (Idempotency-Key = 동일 provider_idempotency_key)
            TOSS-->>RV: 저장된 원 응답 재생
        end
        alt 재시도로 판별됨
            RV->>DB: refund UNKNOWN → SUCCEEDED. 취소가 거절됐으면 REVIEW_REQUIRED
        else 그래도 판별 불가 — 극히 드문 경우만
            rect rgb(255, 244, 229)
                Note over RV,TOSS: 외부 호출 구간 — 2차 수단. 조회 전용
                RV->>TOSS: GET /v1/payments/{paymentKey}
                TOSS-->>RV: 취소 결과 근거
            end
            RV->>DB: 판별되면 SUCCEEDED. 계속 판별 불가면 REVIEW_REQUIRED 로 보류하고 관리자가 해소한다. AP-ORDER-008
        end
        DB-->>RV: commit
    end
```

확정 사항

- 트랜잭션 경계는 다섯 개다. 실패한 결과 트랜잭션, 확정 재시도, 환불 생성(+`provider_idempotency_key` 커밋), 상쇄 확정. 유실 경로에서는 미확정 기록과 판별 결과 트랜잭션이 더해진다. `linked_account` 바인딩 트랜잭션과 `financial_operation` 마커는 없다.
- 외부 호출 횟수: 승인 1회(성공 상태 유지), 확정 재시도에 **0회**, 카드 취소 1회. 유실 시 `Idempotency-Key` 재시도 1회(1차)와 `GET /v1/payments/{paymentKey}` 조회(2차, 극히 드문 경우만)가 추가된다.
- 상태 소유자: `refund (신규) → REQUESTED`와 `REQUESTED → SUCCEEDED`는 환불 서비스, `payment SUCCEEDED → CANCELLED`도 환불 서비스, `listing PAYMENT_PENDING → AVAILABLE`과 `agent PAYMENT_PENDING → PAYMENT_FAILED`는 보상 환불 복구 서비스다(ERD §5.1·§5.2).
- 환불을 만들기 전에 그 결제의 주문이 이미 있는지 본다. 확정이 커밋됐는데 DB의 응답만 끊긴 경우라, 있으면 환불도 알림도 만들지 않는다.
- 상쇄 트랜잭션이 에이전트를 `PAYMENT_FAILED`로 종결하므로 이 결제수단에 걸려 있던 **지연 해지도 그 시점에 마무리된다**(API `DELETE /api/payment-methods/{id}` 부수 효과 3, SEQ-12).

> SEQ-09는 세 경로가 같은 매물 행 잠금을 두고 경쟁할 때 누가 이기고 진 쪽이 금융망을 호출하지 않은 채 어떻게 끝나는지를 보인다. 요구사항: AP-MATCH-008, AP-PAY-009, AP-PAY-010, AP-TEST-001.

### SEQ-09 자동매칭·수동구매·두 서버가 한 매물 경쟁
```mermaid
sequenceDiagram
%% SEQ-09 자동매칭·수동구매·두 서버가 한 매물 경쟁
    autonumber
    actor Seller as 판매자
    participant SA as 서버A
    actor MB as 수동 구매자
    participant SB as 서버B 수동구매 API
    participant SC as 서버C 복구 스캔 매처
    participant DB as MySQL
    participant TOSS as 토스페이먼츠

    par 자동 매칭 레인 — 매물 등록·수정 트리거
        Seller->>SA: 매물 등록 또는 수정
        rect rgb(226, 240, 255)
            Note over SA,DB: 등록·수정 트랜잭션이 매물 행 잠금을 보유한 채 매칭까지 실행한다
            SA->>DB: SELECT listing FOR UPDATE. 잠금 획득
            SA->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:A AND status=ACTIVE AND version=읽은 값. 영향 행 1
            SA->>DB: listing AVAILABLE → PAYMENT_PENDING, payment REQUESTED 생성
            DB-->>SA: commit. 잠금 해제
        end
    and 수동 구매 레인
        Note right of MB: 위젯 경로다. 프론트엔드가 토스페이먼츠 결제위젯으로 카드 인증을 먼저 마치고 paymentKey·orderId·amount 를 받는다. 등록해 둔 카드를 지목하면 위젯 없이 빌링 승인으로 간다(AP-PAY-010). 어느 쪽이든 서버는 카드 원문·CVC 를 전혀 받지 않는다
        MB->>SB: POST /api/listings/5120/purchase with paymentKey, orderId, amount, expectedUnitPrice
        SB->>DB: SELECT listing FOR UPDATE. 잠금 대기
    and 두 번째 자동 매처 레인
        SC->>DB: SELECT listing FOR UPDATE. 잠금 대기
    end

    Note over SA,SC: 등록·수정 트랜잭션이 이미 잠금을 보유했으므로 그 경쟁에서는 자동 매칭이 항상 이긴다. AP-MATCH-008
    DB-->>SB: 잠금 획득. listing.status = PAYMENT_PENDING
    SB->>SB: 바뀐 상태를 보고 종료. 제공자 호출 0회
    SB-->>MB: 409 LISTING_NOT_AVAILABLE. POST /v1/payments/confirm 미호출
    DB-->>SC: 잠금 획득. listing.status = PAYMENT_PENDING
    SC->>SC: 첫 줄에서 종료. 후보 에이전트에게 알림을 보내지 않는다

    rect rgb(255, 244, 229)
        Note over SA,TOSS: 외부 호출 구간 — 승리한 경로만 승인 1회. 중복 승인 0회
        SA->>TOSS: POST /v1/billing/{billingKey} customerKey, amount, orderId, orderName (Idempotency-Key = provider_idempotency_key)
        TOSS-->>SA: paymentKey, status=DONE. 명확한 성공
    end
    rect rgb(226, 240, 255)
        Note over SA,DB: 결과 트랜잭션. 유일 제약이 마지막 방어선이다
        SA->>DB: payment SUCCEEDED, provider_payment_key 기록, order PAID, listing SOLD, agent DONE
        Note right of DB: ux_order_listing 매물당 주문 1건, ux_order_payment 결제당 주문 1건, ux_payment_agent 와 ux_order_agent 에이전트당 1건, ux_payment_provider_idem·ux_payment_provider_order 로 제공자 호출 중복도 방지된다
        DB-->>SA: commit
    end
    Note over SB,SC: 일반 경쟁 — 에이전트 트리거 매칭·복구 스캔·두 수동 구매자끼리는 먼저 매물 행 잠금을 잡은 쪽이 이기고 진 쪽은 바뀐 상태를 보고 종료한다
    Note over MB,SB: 같은 멱등키·같은 지문의 재요청은 원 응답을 재생하고 새 결제를 만들지 않는다. 다른 지문은 409 IDEMPOTENCY_KEY_REUSED 다. AP-PAY-009
```

확정 사항

- 트랜잭션 경계: 승자의 등록·매칭·선점 트랜잭션 하나와 결과 트랜잭션 하나. 패자는 잠금 획득 후 상태 확인만 하고 자기 트랜잭션을 끝낸다.
- 외부 호출 횟수: 승자 승인 1회(자동구매는 `POST /v1/billing/{billingKey}` 빌링 승인, 수동구매는 위젯 키를 보냈으면 `POST /v1/payments/confirm` 결제 승인, 등록 카드를 지목했으면 자동구매와 같은 빌링 승인 — 어느 쪽이든 승인 후에는 같은 `payment`·`order` 흐름으로 합류한다, AP-PAY-010). 이 다이어그램은 위젯 경로를 그린다. **패자 두 경로 모두 0회** — 수동 구매자는 승인을 호출하기 전에 409로 끝나고, 두 번째 매처는 첫 줄에서 종료한다.
- 상태 소유자: `listing`과 `agent`, `payment`의 전이는 잠금을 보유한 매칭 서비스 한 곳뿐이며, 유일 제약이 애플리케이션 로직 밖의 마지막 방어선이다.

> SEQ-10은 서로 다른 두 매물이 같은 에이전트를 동시에 선택했을 때 조건부 갱신 한 줄이 승자를 결정한다는 것을 보인다. 요구사항: AP-MATCH-008, AP-PAY-009, AP-TEST-001.

### SEQ-10 두 매물이 한 에이전트 경쟁
```mermaid
sequenceDiagram
%% SEQ-10 두 매물이 한 에이전트 경쟁
    autonumber
    participant M1 as 매처1 매물 L1
    participant M2 as 매처2 매물 L2
    participant DB as MySQL
    participant PO as PaymentOrchestrator
    participant TOSS as 토스페이먼츠

    Note over M1,M2: L1 과 L2 는 서로 다른 행이므로 두 매처 모두 각자의 매물 행 잠금을 동시에 획득한다
    par 매처1
        rect rgb(226, 240, 255)
            Note over M1,DB: L1 선점 트랜잭션
            M1->>DB: SELECT listing L1 FOR UPDATE. AVAILABLE 확인
            M1->>DB: 후보 에이전트 조회. 1순위는 에이전트 A
            M1->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:A AND status=ACTIVE AND version=읽은 값
            DB-->>M1: 영향 행 1. 계속 진행
            M1->>DB: listing L1 PAYMENT_PENDING, payment REQUESTED 생성
            DB-->>M1: commit
        end
    and 매처2
        rect rgb(226, 240, 255)
            Note over M2,DB: L2 선점 트랜잭션
            M2->>DB: SELECT listing L2 FOR UPDATE. AVAILABLE 확인
            M2->>DB: 후보 에이전트 조회. 1순위는 같은 에이전트 A
            M2->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:A AND status=ACTIVE AND version=읽은 값
            DB-->>M2: 영향 행 0. 이미 PAYMENT_PENDING
            M2->>M2: 해당 후보를 건너뛴다
            alt 다음 후보 에이전트 있음
                M2->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:B AND status=ACTIVE AND version=읽은 값
                M2->>DB: listing L2 PAYMENT_PENDING, payment REQUESTED 생성
            else 후보 전원 탈락
                M2->>DB: 아무 상태도 바꾸지 않는다. listing L2 는 AVAILABLE 유지
                Note right of M2: 금융망 호출 0회. 다음 트리거나 복구 스캔에서 재시도
            end
            DB-->>M2: commit
        end
    end
    rect rgb(255, 244, 229)
        Note over M1,TOSS: 외부 호출 구간 — 에이전트 A 승인 1회. 이중 승인 0회
        M1->>PO: 승인 위임
        PO->>TOSS: POST /v1/billing/{billingKey} customerKey, amount, orderId, orderName (Idempotency-Key = provider_idempotency_key)
        TOSS-->>PO: 결과
    end
    Note over M2,DB: ux_payment_agent 와 ux_order_agent 가 에이전트당 결제·성공 주문 하나를 마지막으로 보장한다. AP-PAY-009
    Note over M1,TOSS: 조건부 갱신을 통과한 트랜잭션만 결제를 계속한다. 에이전트 행에는 조회 잠금을 걸지 않는다. 대신 선점 직전에 payment_method 를 FOR SHARE 로 잡아 카드 해지와 잠금 순서를 맞춘다. SEQ-12
```

확정 사항

- 트랜잭션 경계: 매물마다 독립된 선점 트랜잭션 두 개.
- 외부 호출 횟수: 승자 1회. 패한 매처는 다음 후보가 있으면 그 후보로 1회, 없으면 **0회**.
- 상태 소유자: `agent ACTIVE → PAYMENT_PENDING`은 매칭 서비스이고, 조건부 `UPDATE`의 영향 행이 1인 트랜잭션만 계속한다. 0행이면 후보를 건너뛴다. 조건을 읽은 뒤 사용자가 수정해도 `version`이 달라 0행이고, 그 에이전트는 수정 커밋 뒤의 탐색이나 복구 스캔이 새 조건으로 다시 본다.

> SEQ-11은 만료 스케줄러와 매칭 선점이 같은 에이전트를 두고 경쟁할 때 `PAYMENT_PENDING`이 우선한다는 것을 보인다. 요구사항: AP-REC-003, AP-REG-005, AP-MATCH-008.

### SEQ-11 만료와 PAYMENT_PENDING 경쟁
```mermaid
sequenceDiagram
%% SEQ-11 만료와 PAYMENT_PENDING 경쟁
    autonumber
    participant EX as AgentExpiryScheduler
    participant LM as ListingMatchingService
    participant DB as MySQL
    participant PO as PaymentOrchestrator
    participant NS as NotificationService
    actor Buyer as 구매자
    participant API as GETIT API

    EX->>DB: ix_agent_expiry 스캔. min 만료시각과 마지막 회차 시작시각 중 빠른 값이 경과한 행 조회
    Note over EX,LM: 두 경로가 같은 agent 행에 조건부 갱신을 시도한다. 정확히 하나만 영향 행 1을 얻는다
    alt 매칭이 먼저 조건부 갱신에 성공
        par 매칭 레인
            rect rgb(226, 240, 255)
                Note over LM,DB: 선점 트랜잭션. 매물 행 잠금 보유
                LM->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:id AND status=ACTIVE AND version=읽은 값
                DB-->>LM: 영향 행 1
                LM->>DB: listing PAYMENT_PENDING, payment REQUESTED 생성
                DB-->>LM: commit
            end
        and 만료 레인
            rect rgb(226, 240, 255)
                Note over EX,DB: 만료 트랜잭션. 상태 소유자 = 만료 스케줄러
                EX->>DB: UPDATE agent SET status=EXPIRED, version+1 WHERE id=:id AND status=ACTIVE AND expires_at 경과
                DB-->>EX: 영향 행 0. 만료 스케줄러는 PAYMENT_PENDING 에이전트를 건드리지 않는다
                DB-->>EX: commit. 아무 상태도 바꾸지 않는다
            end
        end
        LM->>PO: 카드 승인 1회
        PO->>DB: 결과 확정. agent 는 DONE 또는 PAYMENT_FAILED 로 종결한다
        Note over EX,PO: 만료 시각이 지났더라도 진행 중 승인은 그대로 확정한다. EXPIRED 로 되돌리지 않는다
    else 만료가 먼저 조건부 갱신에 성공
        par 만료 레인
            rect rgb(226, 240, 255)
                Note over EX,NS: 만료 트랜잭션
                EX->>DB: UPDATE agent SET status=EXPIRED, version+1 WHERE id=:id AND status=ACTIVE AND expires_at 경과
                DB-->>EX: 영향 행 1. agent ACTIVE → EXPIRED
                EX->>NS: 만료 알림 저장
                NS->>DB: INSERT notification
                NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). AP-NOTIFY-001
                DB-->>EX: commit
            end
        and 매칭 레인
            rect rgb(226, 240, 255)
                Note over LM,DB: 선점 트랜잭션
                LM->>DB: UPDATE agent SET status=PAYMENT_PENDING, version+1 WHERE id=:id AND status=ACTIVE AND version=읽은 값
                DB-->>LM: 영향 행 0. 후보를 건너뛴다
                LM->>DB: listing 은 AVAILABLE 유지. payment 미생성
                DB-->>LM: commit
            end
        end
        Note over NS,LM: 만료 SMS 발송은 이 트랜잭션 밖, 커밋 뒤 릴레이가 대기줄을 브로커로 옮기고 소비자가 한다. AP-NOTIFY-001
        Note over LM,PO: 이 경로의 금융망 호출은 0회다
    end

    Buyer->>API: PAYMENT_PENDING 에이전트에 수정·연장·취소 요청
    API-->>Buyer: 409 상태 충돌. status 와 version 을 바꾸지 않는다. AP-REG-005
    Note over Buyer,DB: 요청이 ACTIVE 를 읽은 뒤 선점이나 만료가 먼저 커밋해도 409다. 선점과 만료가 version 을 올리므로 요청의 갱신이 0행이 된다
    Note over EX,API: 종결 상태 DONE·PAYMENT_FAILED·PAYMENT_METHOD_INVALID·CANCELLED·EXPIRED 에서 나가는 전이는 없다
```

확정 사항

- 트랜잭션 경계: 만료 트랜잭션과 선점 트랜잭션이 독립적으로 같은 행에 조건부 갱신을 시도하고, 정확히 하나만 1행을 얻는다.
- 외부 호출 횟수: 만료 처리 자체는 **0회**. 매칭이 이겼을 때만 승인 1회.
- 상태 소유자: `agent ACTIVE → EXPIRED`는 만료 스케줄러, `ACTIVE → PAYMENT_PENDING`은 매칭 서비스, `PAYMENT_PENDING → DONE|PAYMENT_FAILED`는 결제 결과 서비스다.

---

## 4. 결제수단 종료와 알림

> SEQ-12는 진행 중 결제를 보호하기 위한 지연 해지와, 토스페이먼츠 빌링키 삭제의 재호출 안전성이 미확인이라 **GETIT 쪽 `REVOKED` 커밋을 항상 먼저 확정**하고 그 뒤에 삭제 호출을 시도하는 순서를 보인다. 요구사항: AP-REG-008, AP-REG-005, AP-NOTIFY-001, AP-NOTIFY-003.

### SEQ-12 자동결제 카드 해지
```mermaid
sequenceDiagram
%% SEQ-12 자동결제 카드 해지
    autonumber
    actor Buyer as 구매자
    participant API as GETIT API
    participant DB as MySQL
    participant PO as PaymentOrchestrator
    participant RVK as RevocationFinalizer
    participant TOSS as 토스페이먼츠
    participant NS as NotificationService
    participant SMS as SMS Provider

    Buyer->>API: DELETE /api/payment-methods/7?version=0 + Idempotency-Key
    Note over API,DB: 판매가 끝나지 않은 판매자의 마지막 카드면 여기서 409로 끝난다. ESCROW-PT-001
    rect rgb(226, 240, 255)
        Note over API,DB: TX1 결제수단 행 잠금과 참조 에이전트 정리. 외부 호출 0회
        API->>DB: 요청자의 활성 payment_method 를 id 순서로 FOR UPDATE. status=ACTIVE 와 version 일치 확인
        Note right of DB: 잠금 순서는 카드, 에이전트다. 매칭 선점도 같은 순서라 서로 교착하지 않는다
        API->>DB: ix_agent_payment_method 로 참조 에이전트 조회
        API->>DB: ACTIVE 에이전트 → PAYMENT_METHOD_INVALID, 각 version 1 증가
        alt PAYMENT_PENDING 에이전트가 하나라도 있음
            API->>DB: revocation_requested_at=now 기록. payment_method 는 ACTIVE 유지, version 1 증가
            Note right of DB: 이 시점부터 새 에이전트는 이 결제수단을 선택할 수 없다. 제공자 해지 호출은 하지 않는다
            DB-->>API: commit
            API-->>Buyer: 200 OK revocation=DEFERRED, deferredAgentIds 포함
        else 지연 사유 없음
            DB-->>API: commit
        end
    end

    Note over PO,RVK: 지연된 경우 — 진행 중 결제가 확정될 때까지 기다린다. AP-REG-005
    PO->>DB: PAYMENT_PENDING 결제가 SUCCEEDED 또는 FAILED 로 확정. agent 는 DONE 또는 PAYMENT_FAILED 로 종결
    RVK->>DB: 30초 주기 스캔. ix_payment_method_revocation 에서 PAYMENT_PENDING 에이전트가 없는 결제수단을 찾는다
    Note over RVK,DB: revocation_requested_at 이 영속되므로 서버가 재시작해도 이어진다

    rect rgb(226, 240, 255)
        Note over RVK,DB: TX2 GETIT 쪽 해지를 먼저 확정한다. financial_operation 마커는 없다 — 빌링키 삭제 호출 전에 사용자 관점의 해지를 항상 먼저 성립시키기 위해서다(`docs/integrations/toss-payments-contract.md`)
        RVK->>DB: SELECT payment_method FOR UPDATE. 스캔 뒤 바뀌었을 수 있어 해지 대기인지 다시 확인
        RVK->>DB: payment_method ACTIVE → REVOKED
        RVK->>NS: 해지 알림 저장. 종료된 에이전트는 개수로만 표기하고 제공자 식별자를 넣지 않는다
        NS->>DB: INSERT notification
        NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). AP-NOTIFY-001
        DB-->>RVK: commit
    end
    Note over NS,SMS: 발송은 이 트랜잭션 밖, 커밋 뒤 릴레이가 대기줄을 브로커로 옮기고 소비자가 한다. AP-NOTIFY-001

    rect rgb(255, 244, 229)
        Note over RVK,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 빌링키 삭제 1회. 재호출 안전성은 원문 미확인이므로 GETIT 쪽 상태는 이미 REVOKED로 확정된 뒤에만 이 호출을 시도한다
        RVK->>TOSS: 빌링키 삭제 API billingKey
        alt 성공
            TOSS-->>RVK: 삭제 확인. 제공자 쪽 빌링키도 정리된다
        else 실패 또는 응답 유실
            TOSS--xRVK: 실패 또는 타임아웃
            Note over RVK,TOSS: 재시도하지 않는다. payment_method 는 이미 REVOKED 이므로 사용자 관점의 해지는 이미 성립했다. 제공자 쪽 빌링키 잔존은 감사팀이 별도로 정리한다
        end
    end
```

확정 사항

- 트랜잭션 경계는 두 개다. 참조 에이전트 정리, 해지 확정. 지연된 경우 두 번째 트랜잭션은 결제 확정 뒤로 미뤄진다. `financial_operation` 마커는 없다 — `payment_method`는 이 테이블을 쓰지 않는다.
- **순서가 SSAFY 시절과 반대다.** GETIT 쪽 `REVOKED` 커밋이 먼저이고 빌링키 삭제 호출은 그 뒤를 잇는다. 삭제 호출이 실패하거나 유실돼도 재시도하지 않는다 — GETIT 쪽 상태는 이미 확정돼 있으므로 사용자 응답에 영향이 없다.
- 외부 호출 횟수: 빌링키 삭제 1회. 지연 판정 시점의 제공자 호출은 **0회**. 삭제 실패 시 추가 재호출은 **0회**(재호출 안전성이 원문 미확인이라 함부로 재시도하지 않는다). 웹 푸시·SMS 발송은 이 트랜잭션 밖, 릴레이와 소비자가 커밋 뒤에 한다(AP-NOTIFY-001).
- 상태 소유자: `agent ACTIVE → PAYMENT_METHOD_INVALID`는 결제수단 해지 서비스, `payment_method ACTIVE → REVOKED`는 해지 마무리 작업이다.
- 지연 해지의 해소 조건은 "`PAYMENT_PENDING` 에이전트가 종결할 것" 하나다. 승인 후 확정 불가로 보상 환불이 끝나는 경로도 에이전트를 `PAYMENT_FAILED`로 종결하므로(SEQ-08, ERD §5.2 `보상 환불 복구 서비스` 행) 같은 스캔으로 마무리된다. **`PAYMENT_PENDING`에서 나가는 전이가 `DONE`과 `PAYMENT_FAILED` 둘뿐이므로 지연 해지가 영구히 남는 경우는 없다.**

> SEQ-13은 웹 알림 원본과 발송 대기줄(아웃박스)이 결과 트랜잭션 안에서 함께 저장되고, 발송은 커밋 뒤 릴레이가 메시지 브로커로 옮기고 소비자가 하며, 발송 실패가 거래 상태를 전혀 바꾸지 않고 재시도가 아웃박스로 돌아옴을 보인다. 요구사항: AP-NOTIFY-001, AP-NOTIFY-002, AP-NOTIFY-003, AP-TEST-004.

### SEQ-13 대기줄 등록과 발송 실패
```mermaid
sequenceDiagram
%% SEQ-13 대기줄 등록과 발송 실패
    autonumber
    participant PO as PaymentOrchestrator
    participant DB as MySQL
    participant NS as NotificationService
    participant RL as OutboxRelay
    participant MQ as RabbitMQ
    participant CS as 소비자(PushConsumer·SmsConsumer)
    participant SMS as SMS Provider
    actor Buyer as 구매자

    rect rgb(226, 240, 255)
        Note over PO,NS: 결과 트랜잭션. 웹 알림 원본과 발송 대기줄을 함께 저장한다. AP-NOTIFY-001
        PO->>DB: payment SUCCEEDED, order PAID, listing SOLD, agent DONE
        PO->>NS: 체결 알림 저장 요청
        NS->>DB: INSERT notification. 본문에 제공자 원문 payload·카드번호·CVC·기관 인증정보·정기결제 식별자를 넣지 않는다
        NS->>DB: 보낼 수 있는 채널마다 INSERT notification_delivery(대기줄). 로그인한 구매자만 볼 수 있는 주문 상세 경로 포함
        DB-->>PO: commit
    end
    Note over PO,DB: 상태 소유자는 결제 결과 서비스이며 이 커밋으로 네 상태가 확정된다

    Note over RL,MQ: 커밋 경계 밖. 릴레이는 커밋 뒤 깨어나(없으면 주기적으로) 대기줄을 브로커로 옮긴다. AP-NOTIFY-001
    RL->>DB: 발송 시각이 된 줄 조회
    RL->>MQ: 채널별 큐로 발행
    MQ-->>RL: 수신 확인
    RL->>DB: 확인된 줄 삭제
    MQ->>CS: 메시지 전달
    rect rgb(226, 240, 255)
        Note over CS,DB: 문자 소비자만. 솔라피에 멱등키가 없어 부르기 전에 시작 기록을 자기 트랜잭션으로 커밋한다(설계 2026-12-05 §6.3)
        CS->>DB: INSERT sms_send_attempt(delivery_key, started_at). 이미 있으면 덮어쓰지 않는다
        DB-->>CS: commit
    end
    Note over CS,SMS: 시작 기록만 있고 완료가 없으면(앞 시도가 발송 뒤 죽음) 보내기 전에 솔라피 목록을 delivery_key로 조회해, 접수됐으면 보내지 않고 completed_at만 채운다
    CS->>SMS: 발송 1회
    SMS--xCS: 발송 실패
    CS->>DB: 결과를 기록하지 않고 재시도 줄을 대기줄에 다시 등록한다(재시도 시각을 늦춤)
    Note over DB,RL: 재시도는 브로커가 아니라 아웃박스로 돌아와 릴레이가 다음 차례에 다시 옮긴다
    Note over CS,DB: 롤백 0회. payment SUCCEEDED·order PAID·listing SOLD·agent DONE 이 모두 그대로 유지된다. notification 행도 유지된다. AP-NOTIFY-002
    Buyer->>DB: 웹 알림함 조회
    DB-->>Buyer: 같은 내용의 알림 확인. 웹 푸시·SMS 는 보조 채널이며 거래 상태의 원본이 아니다

    Note over PO,SMS: 대조 경로 — 결과 트랜잭션이 롤백된 경우
    rect rgb(226, 240, 255)
        Note over PO,NS: 롤백되는 트랜잭션
        PO->>DB: 상태 기록 시도
        PO->>NS: 알림 저장 요청
        NS->>DB: INSERT notification
        NS->>DB: INSERT notification_delivery(대기줄)
        DB--xPO: 예외로 전체 롤백
    end
    Note over RL,SMS: 롤백된 트랜잭션은 notification 0건, notification_delivery 0건이므로 릴레이가 옮길 것이 없다. AP-NOTIFY-001
    Note over PO,SMS: 실패 알림은 재등록 안내, 확인 대기 알림은 관리자 확인 중 안내만 담는다. AP-NOTIFY-003
```

확정 사항

- 트랜잭션 경계: 결과 트랜잭션 하나. 웹 알림 원본과 발송 대기줄이 그 안에서 함께 저장된다. 커밋 → 릴레이 → 브로커 → 소비자는 그 밖이며 각 단계가 별도 경계다. 문자 소비자는 솔라피 호출 **전에** `sms_send_attempt` 시작 기록을 자기 트랜잭션으로 커밋하고, 접수를 확인한 뒤 또 다른 트랜잭션에서 `completed_at`을 채운다.
- 외부 호출 횟수: 소비자의 발송 1회 실패, 재승인 **0회**, 롤백 경로에서는 릴레이가 읽을 대기줄 자체가 없다. 문자 재시도는 보내기 전에 접수 조회 1회가 붙는다.
- 상태 소유자: `notification`과 `notification_delivery`는 결과 트랜잭션의 주체가 함께 쓰고, 발송 실패는 어떤 상태의 소유자도 아니므로 아무 전이도 만들지 않으며 아웃박스 줄의 재시도 시각만 바뀐다.

---

## 5. 정산과 환불

> SEQ-14는 1원 인증으로 확보한 판매자 인증 계좌, 구매확정·자동확정의 원자적 정산 생성, 그리고 마커 이후 조회 전용으로만 복구하는 정산 이체를 보인다. 요구사항: AP-ORDER-001, AP-ORDER-002, AP-ORDER-003, AP-ORDER-004, AP-ORDER-008, AP-REG-008, AP-REC-001.

### SEQ-14 구매확정·자동확정과 판매자 정산
```mermaid
sequenceDiagram
%% SEQ-14 구매확정·자동확정과 판매자 정산
    autonumber
    actor Seller as 판매자
    actor Buyer as 구매자
    participant API as GETIT API
    participant DB as MySQL
    participant AC as AutoConfirmScheduler
    participant ST as SettlementTransferService
    participant FIN as SSAFY Financial API
    participant NS as NotificationService
    actor Admin as 관리자

    Note over Seller,FIN: 1단계 — 판매자 연결계좌 1원 인증. AP-REG-008
    Seller->>API: POST /api/linked-accounts with bankCode, accountNo, holderName
    rect rgb(255, 244, 229)
        Note over API,FIN: 제공자 사용자 키 확보. 돈이 움직이지 않으므로 마커를 쓰지 않는다. ACC-BANK-002
        API->>FIN: POST /member apiKey, userId=이메일
        FIN-->>API: userKey 또는 E4002 이미 존재
        API->>FIN: E4002 인 경우에만 POST /member/search 로 기존 userKey 회수
        FIN-->>API: userKey
    end
    rect rgb(226, 240, 255)
        API->>DB: UPDATE user.ssafy_user_key. 이미 채워져 있으면 위 두 호출을 건너뛴다
        DB-->>API: commit
    end
    rect rgb(255, 244, 229)
        Note over API,FIN: 예금주 조회. holder_name 과 bank_code 의 정본이다. AC-ACC-BANK-002
        API->>FIN: inquireDemandDepositAccountHolderName accountNo
        FIN-->>API: bankCode, bankName, accountNo, userName, currency
    end
    rect rgb(226, 240, 255)
        Note over API,DB: 계좌 행 커밋. verified_at=NULL 이면 이체 대상이 아니다
        API->>DB: INSERT linked_account verified_at=NULL, holder_name=userName, bank_code=bankCode. 같은 번호의 미인증 행이 있으면 그 행을 쓴다(ACC-BANK-003)
        API->>DB: INSERT financial_operation owner=LINKED_ACCOUNT type=ACCOUNT_AUTH_OPEN parent=NULL, 새 기관거래고유번호, PREPARED → STARTED
        DB-->>API: commit
    end
    rect rgb(255, 244, 229)
        Note over API,FIN: 외부 호출 구간 — 1원 송금 1회. Header userKey 는 이 판매자의 키다
        API->>FIN: openAccountAuth accountNo, authText
        FIN-->>API: 송금 결과
    end
    Seller->>API: POST /api/linked-accounts/12/verify with authCode
    rect rgb(226, 240, 255)
        Note over API,DB: 검증 자식 작업 마커. 실패 횟수는 가장 최근 ACCOUNT_AUTH_OPEN 을 부모로 둔 실패한 CHECK 만 센다
        API->>DB: INSERT financial_operation ACCOUNT_AUTH_CHECK parent=ACCOUNT_AUTH_OPEN, 새 기관거래고유번호, PREPARED → STARTED
        DB-->>API: commit
    end
    rect rgb(255, 244, 229)
        Note over API,FIN: 외부 호출 구간 — 검증 1회. A1086 은 원 요청 미도달, A1087 과 A1088 은 도달을 뜻하므로 송금을 반복하지 않고 판별한다
        API->>FIN: checkAuthCode accountNo, authText, authCode
        FIN-->>API: H0000 과 REC.status=SUCCESS. H0000 이어도 REC.status=FAIL 이면 실패다
    end
    rect rgb(226, 240, 255)
        API->>DB: linked_account.verified_at=now. authCode 는 저장하지 않고 즉시 폐기
        DB-->>API: commit
    end

    Note over Buyer,AC: 2단계 — 확정. 카드 승인금은 이 시점까지 논리적 에스크로다. AP-ORDER-001
    alt 구매자 구매확정
        Buyer->>API: POST /api/orders/9107/confirm with version + Idempotency-Key
        rect rgb(226, 240, 255)
            Note over API,DB: 확정 트랜잭션. 외부 호출 0회. AP-ORDER-002
            API->>DB: order TICKET_SENT → CONFIRMED, version 1 증가. PAID는 409 ORDER_NOT_MUTABLE(ESCROW-STATE-002)
            API->>DB: INSERT settlement status=REQUESTED, amount=order.total_amount, 수수료 0원, linked_account_id 바인딩, provider_request_id UUID 와 institution_tx_id 20자리 난수 배정. ERD 3.11 은 두 컬럼을 NOT NULL 로 둔다
            DB-->>API: commit
        end
    else 자동확정 스케줄러
        AC->>DB: ix_order_autoconfirm 스캔. 회차 시작시각 더하기 24시간 경과, DISPUTED 제외. AP-ORDER-003
        rect rgb(226, 240, 255)
            Note over AC,DB: 확정 트랜잭션. 발송 표시 시각은 자동확정 시각을 바꾸지 않는다
            AC->>DB: order → CONFIRMED, settlement REQUESTED 생성. provider_request_id 와 institution_tx_id 를 같은 트랜잭션에서 배정
            DB-->>AC: commit
        end
    end

    Note over ST,FIN: 3단계 — 정산 이체. AP-ORDER-004, AP-ORDER-008
    rect rgb(226, 240, 255)
        Note over ST,DB: durable 시작 마커. settlement 행에 이미 있는 마커 값을 확인하고 이체 시작 시각을 커밋한다
        ST->>DB: 조건부 UPDATE settlement.provider_request_started_at=now, linked_account_id=지금 인증된 판매자 계좌 WHERE status=REQUESTED AND provider_request_started_at IS NULL. 영향 행 0이면 다른 실행이 이미 선점했으므로 여기서 끝내고 이체를 발행하지 않는다
        ST->>DB: INSERT financial_operation owner=SETTLEMENT type=ACCOUNT_TRANSFER parent=NULL status=PREPARED. settlement 의 provider_request_id·institution_tx_id 를 그대로 쓴다
        Note right of DB: 마커 3개 컬럼은 현재 유효한 이체 시도를 가리킨다. 첫 시도는 확정 트랜잭션이 배정한 값을 그대로 쓰고, FAILED 재시도만 새 PREPARED 작업의 새 기관거래고유번호로 이 컬럼을 갱신한다. ERD 3.12
        ST->>DB: UPDATE financial_operation status=STARTED
        DB-->>ST: commit
    end
    rect rgb(255, 244, 229)
        Note over ST,FIN: 외부 호출 구간 — DB 트랜잭션 밖. 이체 정확히 1회
        ST->>FIN: updateDemandDepositAccountTransfer 플랫폼 정산 계좌에서 판매자 인증 계좌로 총액. summary 에 settlement.provider_request_id 기록
        alt 명확한 성공
            FIN-->>ST: REC 출금·입금 두 레그의 transactionUniqueNo
        else 명확한 실패
            FIN-->>ST: 실행 전 거절 코드. A1014 잔액 부족, A1016 한도 초과, A1003 계좌번호 등. H1007·Q1000·명세 밖 코드는 응답 유실과 같이 UNKNOWN
        else 응답 유실
            FIN--xST: 타임아웃
        end
    end
    rect rgb(226, 240, 255)
        Note over ST,DB: 이체 결과 트랜잭션. 외부 호출이 끝난 뒤에 상태를 기록한다
        alt 명확한 성공
            ST->>DB: settlement REQUESTED → SUCCEEDED, provider_transaction_id 저장, 작업 STARTED → SUCCEEDED
        else 명확한 실패
            ST->>DB: settlement REQUESTED → FAILED, failure_code 기록, 작업 STARTED → FAILED. order CONFIRMED 는 되돌리지 않는다. A1003 이면 판매자에게 SETTLEMENT_FAILED 알림, 5회째 플랫폼측 실패면 REVIEW_REQUIRED
            Note over ST,DB: 계좌 수정 후 재시도는 원 작업을 부모로 하는 새 PREPARED ACCOUNT_TRANSFER 와 새 기관거래고유번호로만 한다. 원 실패 작업은 재전송하지 않는다
            Note over ST,DB: 플랫폼측 실패인 A1014 잔액 부족과 A1016·A1017 한도 초과는 판매자가 할 일이 없다. 정산·환불 복구 서비스가 ix_settlement_recovery 로 FAILED 를 스캔해 백오프 후 같은 규칙의 새 PREPARED ACCOUNT_TRANSFER 로 재시도한다. API 6.2
        else 응답 유실
            ST->>DB: settlement REQUESTED → UNKNOWN, 작업 STARTED → UNKNOWN. 마커가 있으므로 두 번째 이체를 발행하지 않는다
        end
        DB-->>ST: commit
    end
    opt UNKNOWN 복구. 서버 재시작 후에도 동일
        rect rgb(226, 240, 255)
            Note over ST,DB: 이체를 보낸 뒤 서버가 꺼져 결과를 적지 못한 건. 이체 시작 5분 뒤에 옮긴다
            ST->>DB: settlement REQUESTED → UNKNOWN, 작업 STARTED → UNKNOWN. 이체 재발행 0회
            DB-->>ST: commit
        end
        rect rgb(226, 240, 255)
            Note over ST,DB: 자식 조회 작업 마커 트랜잭션
            ST->>DB: INSERT financial_operation HISTORY_LOOKUP parent=ACCOUNT_TRANSFER, 새 기관거래고유번호, PREPARED → STARTED
            Note right of DB: 조회의 새 봉투 ID 는 settlement 의 마커 3개 컬럼을 덮어쓰지 않고 자기 작업 행에만 남는다
            DB-->>ST: commit
        end
        rect rgb(255, 244, 229)
            Note over ST,FIN: 외부 호출 구간 — 조회 전용. 원거래 상관 축은 summary 에 기록한 provider_request_id 다
            ST->>FIN: inquireTransactionHistoryList 플랫폼 계좌, 기간
            FIN-->>ST: summary 매칭 결과
        end
        rect rgb(226, 240, 255)
            Note over ST,DB: 대사 결과 트랜잭션
            alt 원거래 확인
                ST->>DB: settlement UNKNOWN → SUCCEEDED, 원 이체 작업도 UNKNOWN → SUCCEEDED
            else 내역에 없거나 조회 실패. 보내지 않았다는 증거가 아니므로 FAILED 로 적지 않는다
                ST->>DB: settlement UNKNOWN → REVIEW_REQUIRED. 이체 재발행 0회
            end
            DB-->>ST: commit
        end
        opt 관리자 대사가 필요한 경우
            Admin->>API: GET /api/admin/settlements/review-required
            Admin->>API: POST /api/admin/settlements/771/reconcile
            rect rgb(226, 240, 255)
                Note over API,DB: 관리자 확정 트랜잭션
                API->>DB: settlement REVIEW_REQUIRED → SUCCEEDED 또는 FAILED. AP-REC-001
                API->>DB: INSERT admin_reconciliation_audit(관리자, 대상, 결과, 근거)
                DB-->>API: commit
            end
        end
    end
    ST->>NS: 정산 결과 알림 저장 요청. 알림 원본과 발송 대기줄을 같은 트랜잭션에서 함께 저장하고, 발송은 그 밖에서 커밋 뒤 릴레이·소비자가 한다(AP-NOTIFY-001)
    Note over Buyer,NS: 판매자는 매물 등록 시점에 이미 인증 계좌를 확보했어야 하므로(LIST-REG-007, 2026-09-01 개정) settlement 생성 시점에 계좌가 없어 보류되는 경우가 없다
```

확정 사항

- 트랜잭션 경계는 여덟 개다. 계좌 생성·개시 마커, 검증 마커, 검증 결과, 확정, 이체 마커, 이체 결과, 복구 조회 마커, 대사 결과. 이체 직후 서버가 꺼진 건은 이체 결과 대신 미확정 전환 트랜잭션이 들어간다. 관리자 대사는 아홉 번째 트랜잭션이다. **이체와 조회는 모두 트랜잭션 밖**이며 결과 기록은 언제나 호출이 끝난 뒤의 별도 트랜잭션이다.
- `settlement`의 `provider_request_id`와 `institution_tx_id`는 확정 트랜잭션에서 배정되고(ERD §3.11 NOT NULL), 이체 마커는 그 값을 그대로 쓴다. 마커 3개 컬럼은 현재 유효한 시도를 가리키며 `FAILED` 재시도만 새 `PREPARED` 작업의 새 봉투 ID로 갱신한다. 조회의 새 봉투 ID는 이 컬럼을 덮어쓰지 않는다(ERD §3.12).
- 외부 호출 횟수: 사용자 키 확보 1~2회(계정 생성, `E4002`면 계정 조회 1회 추가. 이미 확보된 판매자는 0회), 예금주 조회 1회, 1원 송금 1회, 코드 검증 1회, 정산 이체 1회, 유실 시 조회 전용 대사 n회, 이체 재발행 **0회**. 확정 트랜잭션 안의 외부 호출은 0회다.
- 상태 소유자: `order → CONFIRMED`는 구매자 또는 자동확정 스케줄러, `settlement (신규) → REQUESTED`는 그 확정 트랜잭션, `REQUESTED → SUCCEEDED|FAILED|UNKNOWN`은 정산 이체 서비스, `UNKNOWN → REVIEW_REQUIRED`와 플랫폼측 실패의 `FAILED → REQUESTED`는 정산·환불 복구 서비스, 상대 계좌측 실패의 `FAILED → REQUESTED`는 판매자, `REVIEW_REQUIRED → SUCCEEDED|FAILED`는 관리자다.

> SEQ-15는 환불의 두 원인이 서로 다른 종결 상태로 끝난다는 것과, 허위 연석 제재의 정확한 범위를 보인다. 판매자 취소는 `CANCELLED`, 구매자 분쟁 승소는 `REFUNDED`다. 환불은 원 결제의 `paymentKey`만으로 되는 토스페이먼츠 카드 취소이므로 `linked_account` 바인딩·1원 인증 대기가 없다 — 카드로 낸 금액이 있는 `SUCCEEDED` 결제에는 `payment.provider_payment_key`가 항상 이미 있다(`docs/integrations/toss-payments-contract.md`). 전액을 포인트로 낸 주문은 취소 호출을 건너뛰고 종결 트랜잭션으로 바로 간다(ESCROW-PT-005). 요구사항: AP-ORDER-005, AP-ORDER-006, AP-ORDER-007, AP-ORDER-008, AP-MATCH-005, AP-NOTIFY-001.

### SEQ-15 판매자 취소·분쟁 승소와 카드 환불
```mermaid
sequenceDiagram
%% SEQ-15 판매자 취소·분쟁 승소와 카드 환불
    autonumber
    actor Seller as 판매자
    actor Buyer as 구매자
    actor Admin as 관리자
    participant API as GETIT API
    participant DB as MySQL
    participant RF as RefundTransferService
    participant TOSS as 토스페이먼츠
    participant NS as NotificationService

    alt 브랜치 A — 판매자 취소. 종결은 CANCELLED
        Seller->>API: POST /api/orders/9107/cancel with version, reason + Idempotency-Key
        API->>DB: order.status 가 PAID 인지 확인. TICKET_SENT 이후는 409 ORDER_NOT_CANCELLABLE
        rect rgb(226, 240, 255)
            Note over API,DB: 취소 트랜잭션. 외부 호출 0회. provider_idempotency_key 를 같은 트랜잭션에서 커밋한다. AP-ORDER-005
            API->>DB: order PAID → REFUND_PENDING, version 1 증가
            API->>DB: INSERT refund status=REQUESTED, cause=SELLER_CANCEL, amount=payment.total_amount 배송비 포함 전액, provider_idempotency_key 커밋
            DB-->>API: commit
        end
    else 브랜치 B — 관리자 분쟁 판정 BUYER_WON. 종결은 REFUNDED
        Buyer->>API: POST /api/orders/9107/disputes. 고정 사유 FALSE_ADJACENCY, 필수 설명, 이미지 증빙 최대 3장 각 5MB
        API->>DB: order PAID 또는 TICKET_SENT → DISPUTED. 자동확정과 정산을 중단한다
        Admin->>API: POST /api/admin/disputes/88/resolve with version, orderVersion, resolution=BUYER_WON, note
        Note over Admin,API: 좌석번호가 연속이 아니라는 사실만으로 허위 연석을 인정하지 않는다. 근거는 같은 회차·층·구역·열 표기와 증빙, 채팅 기록이다. AP-MATCH-005
        rect rgb(226, 240, 255)
            Note over API,DB: 판정 트랜잭션. READ COMMITTED. 환불과 제재를 원자적으로 기록한다. 외부 호출 0회. provider_idempotency_key 를 같은 트랜잭션에서 커밋한다. AP-ORDER-006
            API->>DB: dispute OPEN → RESOLVED, resolution·resolved_by·resolved_at 기록
            API->>DB: order DISPUTED → REFUND_PENDING, version 1 증가
            API->>DB: INSERT refund status=REQUESTED, cause=DISPUTE_BUYER_WON, amount=order.total_amount 전액, provider_idempotency_key 커밋
            API->>DB: 판매자 행을 FOR UPDATE 로 잠근다. 같은 판매자의 동시 판정이 차례로 세어진다. 잠금 순서는 판매자, 매물이다
            API->>DB: INSERT seller_violation type=FALSE_ADJACENCY, sequence_no=기존 확정 횟수 더하기 1, 근거 분쟁과 판정자 참조
            API->>DB: user.seller_status 갱신. 1회는 7일, 2회는 30일 TEMPORARILY_SUSPENDED 와 sell_suspended_until, 3회 이상은 PERMANENTLY_SUSPENDED 이고 sell_suspended_until 은 NULL
            API->>DB: 판매자의 AVAILABLE 매물 전부를 SUSPENDED_BY_POLICY 로 전환. 매칭에서 제외된다. 그 매물의 PENDING 가격제안은 거절한다. OFFER-OFFER-013
            Note right of DB: 진행 중 주문과 이미 예약된 가격제안은 취소하지 않는다. PAYMENT_PENDING·RESERVED·SOLD 매물도 건드리지 않는다
            Note right of DB: 벌금·보증금·잔액 차감·추가 금전 공제는 없고 review_score 도 직접 차감하지 않는다
            DB-->>API: commit
        end
        Note over Admin,DB: 임시 정지가 끝나면 정지 만료 스케줄러가 seller_status 를 ACTIVE 로 되돌리지만 매물은 자동 재활성화하지 않는다. 판매자가 직접 수동 재활성화하고 그 즉시 매칭이 재실행된다
        Note over Admin,DB: 사유가 FALSE_ADJACENCY 가 아닌 BUYER_WON 은 제재를 기록하지 않는다. 판매자 귀책 사유(TICKET_NOT_DELIVERED·TICKET_INFO_MISMATCH·UNUSABLE_OR_DUPLICATE_TICKET·FALSE_FACE_VALUE)면 같은 판정 트랜잭션에 cancellation_penalty REQUESTED 를 넣고 청구는 커밋 이후 판매자 취소와 같은 절차로 한다. OTHER 는 환불만 만든다. ESCROW-PT-004. SELLER_WON 은 order 를 CONFIRMED 로 바꾸고 전액 정산한다
    end

    Note over RF,TOSS: 공통 취소 단계. 두 브랜치 모두 같은 절차를 쓴다. 카드로 낸 금액이 있으면 payment.provider_payment_key 는 항상 이미 있고, 대기 없이 곧바로 진입한다. 전액 포인트면 외부 호출을 건너뛴다
    rect rgb(255, 244, 229)
        Note over RF,TOSS: 외부 호출 구간 — DB 트랜잭션 밖. 카드 취소 1회. 구매자의 계좌 연결 여부와 무관하게 즉시 실행한다
        RF->>TOSS: POST /v1/payments/{paymentKey}/cancel cancelReason (Idempotency-Key = refund.provider_idempotency_key)
        TOSS-->>RF: cancels[].transactionKey
    end
    rect rgb(226, 240, 255)
        Note over RF,NS: 종결 트랜잭션. 원인에 따라 종결 상태가 갈린다. AP-ORDER-007
        RF->>DB: refund REQUESTED → SUCCEEDED, provider_cancel_key 기록
        RF->>DB: payment SUCCEEDED → CANCELLED. 카드 취소로 결제가 상쇄되었다는 뜻이다
        alt cause 가 SELLER_CANCEL
            RF->>DB: order REFUND_PENDING → CANCELLED
        else cause 가 DISPUTE_BUYER_WON
            RF->>DB: order REFUND_PENDING → REFUNDED
        end
        RF->>DB: 쓴 포인트가 있으면 REDEMPTION_REVERSED 로 복원. ESCROW-PT-005
        RF->>NS: 환불 완료 알림을 구매자와 판매자에게 각 1건 저장
        DB-->>RF: commit
    end
    opt 취소 응답 유실. 서버 재시작 후에도 동일
        rect rgb(226, 240, 255)
            Note over RF,DB: 미확정 기록 트랜잭션. 두 번째 취소를 발행하지 않는다
            RF->>DB: refund REQUESTED → UNKNOWN
            DB-->>RF: commit
        end
        rect rgb(255, 244, 229)
            Note over RF,TOSS: 외부 호출 구간 — 1차 수단. 같은 provider_idempotency_key 로 재시도해 원 응답을 재생받는다
            RF->>TOSS: POST /v1/payments/{paymentKey}/cancel 재시도 (Idempotency-Key = 동일 provider_idempotency_key)
            TOSS-->>RF: 저장된 원 응답 재생
        end
        alt 재시도로 판별됨
            RF->>DB: refund UNKNOWN → SUCCEEDED. 취소가 거절됐으면 REVIEW_REQUIRED
        else 그래도 판별 불가 — 극히 드문 경우만
            rect rgb(255, 244, 229)
                Note over RF,TOSS: 외부 호출 구간 — 2차 수단. 조회 전용
                RF->>TOSS: GET /v1/payments/{paymentKey}
                TOSS-->>RF: 취소 결과 근거
            end
            RF->>DB: 판별되면 SUCCEEDED. 계속 판별 불가면 REVIEW_REQUIRED 로 보류하고 관리자가 해소한다. AP-ORDER-008
        end
        DB-->>RF: commit
        opt 관리자 대사가 필요한 경우
            Admin->>API: GET /api/admin/refunds/review-required
            Admin->>API: POST /api/admin/refunds/512/reconcile
            rect rgb(226, 240, 255)
                Note over API,DB: 관리자 확정 트랜잭션. 조회 근거로 확정한다
                API->>DB: refund REVIEW_REQUIRED → SUCCEEDED 또는 FAILED
                API->>DB: INSERT admin_reconciliation_audit(관리자, 대상, 결과, 근거). AP-REC-001
                DB-->>API: commit
            end
        end
    end
```

확정 사항

- 트랜잭션 경계: 원인별 생성 트랜잭션 하나(+ `provider_idempotency_key` 커밋), 종결 트랜잭션. 유실 경로에는 미확정 기록, 판별 결과, 관리자 확정 트랜잭션이 더해진다. `linked_account` 바인딩도 `financial_operation` 마커도 없다 — 카드 취소 1회만으로 끝난다.
- **계좌 연결 대기가 없어졌다.** SSAFY 계좌 이체 시절에는 `refund.linked_account_id`가 NULL인 동안 이체 단계에 진입하지 않고 1원 인증을 기다렸지만, 토스페이먼츠 카드 취소는 원 결제의 `paymentKey`만 있으면 되므로 그런 보류 자체가 없다.
- 외부 호출 횟수: 카드 취소 1회, 유실 시 `Idempotency-Key` 재시도 1회(1차)와 `GET /v1/payments/{paymentKey}` 조회(2차, 극히 드문 경우만). 판정·취소 트랜잭션 안의 외부 호출은 0회다.
- 상태 소유자: `order PAID → REFUND_PENDING`은 판매자, `DISPUTED → REFUND_PENDING`과 제재 기록은 관리자 판정 트랜잭션, `refund REQUESTED → SUCCEEDED`와 `payment SUCCEEDED → CANCELLED`, `order REFUND_PENDING → CANCELLED|REFUNDED`는 환불 서비스다.
- 종결 상태의 분기는 `refund.cause` 하나로 결정된다. `SELLER_CANCEL`은 `CANCELLED`, `DISPUTE_BUYER_WON`은 `REFUNDED`이며 카드 취소 성공 전에는 어느 쪽도 종결로 표시하지 않는다.

---

## 6. 요구사항 추적

| 요구사항 | 이를 보이는 시퀀스 |
|---|---|
| AP-REG-001 ~ AP-REG-003 | SEQ-01 |
| AP-REG-004 ~ AP-REG-007 | SEQ-05, SEQ-11 |
| AP-REG-008 | SEQ-01, SEQ-12, SEQ-14 |
| AP-MATCH-001 | SEQ-01, SEQ-02, SEQ-03 |
| AP-MATCH-002 | SEQ-02, SEQ-05 |
| AP-MATCH-003 | SEQ-01, SEQ-03 |
| AP-MATCH-004 ~ AP-MATCH-007 | SEQ-01, SEQ-02 |
| AP-MATCH-008 | SEQ-09, SEQ-10, SEQ-11 |
| AP-MATCH-009 | SEQ-03 |
| AP-PAY-001 | SEQ-01, SEQ-02, SEQ-04 |
| AP-PAY-002 | SEQ-04 |
| AP-PAY-003 | SEQ-04, SEQ-06, SEQ-07 |
| AP-PAY-004 | SEQ-05, SEQ-07 |
| AP-PAY-005, AP-PAY-006 | SEQ-06 |
| AP-PAY-007 | SEQ-07 |
| AP-PAY-008 | SEQ-08 |
| AP-PAY-009 | SEQ-09, SEQ-10 |
| AP-PAY-010 | SEQ-04, SEQ-06, SEQ-09 |
| AP-REC-001 | SEQ-07, SEQ-14, SEQ-15 |
| AP-REC-002 | SEQ-03, SEQ-08, SEQ-14 |
| AP-REC-003 | SEQ-11 |
| AP-NOTIFY-001 ~ AP-NOTIFY-003 | SEQ-13, SEQ-04, SEQ-05, SEQ-07 |
| AP-NOTIFY-004 | SEQ-04, SEQ-06, SEQ-13 |
| AP-ORDER-001 | SEQ-04, SEQ-14 |
| AP-ORDER-002, AP-ORDER-003 | SEQ-14 |
| AP-ORDER-004 | SEQ-14 |
| AP-ORDER-005, AP-ORDER-006 | SEQ-15 |
| AP-ORDER-007 | SEQ-08, SEQ-15 |
| AP-ORDER-008 | SEQ-14, SEQ-15 |
| AP-TEST-001 | SEQ-09, SEQ-10 |
| AP-TEST-002 | SEQ-04, SEQ-05, SEQ-06, SEQ-07 |
| AP-TEST-003 | SEQ-08, SEQ-14 |
| AP-TEST-004 | SEQ-13 |
