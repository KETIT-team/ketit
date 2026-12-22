# GETIT 설계 문서

GETIT은 티켓 중고거래 플랫폼이다. 일반거래·더치옥션·조건 기반 자동결제(예약구매)·조건 검색 챗봇 네 가지를 다루며, 거래 모델은 에스크로다(카드 승인 → 판매자 전달 → 구매자 인수 → 구매확정 → 판매자 계좌 정산). `docs/`의 문서 집합은 그 설계를 구현 가능한 수준까지 내린 결과물이다. 프로젝트의 전제는 [`decisions/0001-production-premise.md`](decisions/0001-production-premise.md)에 있다. 문서들은 2026-08-25 설계 한 편에서 파생됐고, 기능 요구사항 정의서 → ERD → API 명세 → 시퀀스 다이어그램 순으로 서로를 참조한다.

**2026-12-22 기준 규모: 요구사항 문서 7개 / 요구사항 314개, API 엔드포인트 122개, ERD 엔터티 37개, 시퀀스 다이어그램 15개.**

## 문서 지도

| 문서 | 무엇이 들어있나 | 언제 보나 |
|---|---|---|
| [`decisions/`](decisions/README.md) | 되돌리기 어려운 결정과 그 이유, 버린 대안. 0001이 프로젝트 전제 | 방식을 고르기 전, 그리고 "왜 이렇게 됐나"를 알아야 할 때 |
| [`superpowers/specs/2026-08-25-getit-design.md`](superpowers/specs/2026-08-25-getit-design.md) | 2026-08-25의 최초 설계 기록. 아키텍처·거래 모델·상태머신·테스트 전략 | 처음 설계의 배경을 알아야 할 때. 지금의 규칙은 요구사항을 본다 |
| [`requirements/automatic-purchase-requirements.md`](requirements/automatic-purchase-requirements.md) | 자동구매(예약구매) 요구사항 51개 `AP-*`. 상태 어휘, 매칭·카드결제·복구·알림·정산 연계 | 자동구매 관련 어떤 작업이든. 상태 어휘의 정본 |
| [`requirements/escrow-order-requirements.md`](requirements/escrow-order-requirements.md) | 주문 생명주기와 수동구매·제안가 결제 요구사항 36개 `ESCROW-*`, 분쟁, 금액 계산, 취소 페널티·포인트 | 주문 상태 전이, 분쟁, 에스크로 금액, 판매자 취소 페널티. **HTTP 오류코드 관례(§1.2)도 여기** |
| [`requirements/account-requirements.md`](requirements/account-requirements.md) | 회원·인증·프로필·리뷰·알림함·판매자 제재 요구사항 47개 `ACC-*` | 로그인, 휴대전화 인증, 신뢰점수, 제재 표시 |
| [`requirements/listing-requirements.md`](requirements/listing-requirements.md) | 매물 등록·수정·좌석·배송·더치옥션·홈 DUTCH·홈 최신 매물·티켓 OCR 자동 채움 요구사항 44개 `LIST-*`(등록에는 판매자 인증 계좌가 필요하다) | 매물 등록 폼, 매물 상태 전이, 더치 가격·홈 노출 규칙, OCR 자동 채움 |
| [`requirements/offer-chat-requirements.md`](requirements/offer-chat-requirements.md) | 채팅방·가격제안·10분 예약 요구사항 32개 `OFFER-*`. 채팅방은 결제(주문 생성) 시점에만 만들어진다 — 결제 전 협상은 가격제안만으로 한다(2026-09-01 개정) | 채팅, 가격제안, 수락 후 결제 권한 |
| [`requirements/search-requirements.md`](requirements/search-requirements.md) | 검색 필터·정렬·검색 챗봇 요구사항 44개 `SRCH-*`. 줄거리·분위기 주제를 공연 집합으로 해석하는 규칙 포함(2026-09-25) | 검색 화면, 필터 조합, 챗봇 |
| [`requirements/performance-catalog-requirements.md`](requirements/performance-catalog-requirements.md) | 공연·회차 카탈로그, KOPIS 야간 적재, 정가 검증, 공연 탐색·공식 구역·포스터 이미지 전달·소개 이미지 줄거리 요구사항 60개 `PERF-*` | 공연 탐색·회차 선택·정가 상한 |
| [`erd/getit-erd.md`](erd/getit-erd.md) | 플랫폼 스키마 전체. 엔터티 37개의 컬럼·제약·인덱스·상태 전이표(포인트·취소 페널티 포함) | 테이블/엔티티/마이그레이션을 만들 때. 컬럼 이름의 유일한 정본 |
| [`api/trade-api.md`](api/trade-api.md) | 결제수단·연결계좌·에이전트·주문·관리자 엔드포인트 34개 + **공통 규약(§1)** | 자동구매 API. 인증·페이지네이션·`version`·`Idempotency-Key`·오류 형태의 정본 |
| [`api/account-api.md`](api/account-api.md) | 계정·프로필·리뷰·알림·포인트 내역·웹 푸시 구독 엔드포인트 29개 | 회원 관련 API |
| [`api/offer-chat-api.md`](api/offer-chat-api.md) | 채팅·가격제안 엔드포인트 13개(채팅방 개설 엔드포인트 없음 — 방은 결제 시 서버가 만든다) | 채팅/제안 API |
| [`api/listing-api.md`](api/listing-api.md) | 매물 엔드포인트 10개(홈 DUTCH·홈 최신 매물·티켓 OCR 자동 채움 포함) + 매물 측 스케줄러 | 매물 API |
| [`api/order-api.md`](api/order-api.md) | 주문·분쟁 엔드포인트 8개 | 주문 조회·전이·분쟁 접수 API |
| [`api/performance-catalog-api.md`](api/performance-catalog-api.md) | 공연·회차·공연별 매물·공식 구역·포스터 이미지 엔드포인트 25개 | 공연 카탈로그 API |
| [`api/search-api.md`](api/search-api.md) | 검색·챗봇 엔드포인트 3개 | 검색 API |
| `api/*-api-review-table.md` (7개) | 각 API 문서의 엔드포인트별 근거 요구사항 ID와 공통 규약 준수를 한 행씩 정리한 검토 표 | 명세를 리뷰할 때, 새 엔드포인트의 근거 ID를 확인할 때 |
| [`sequences/automatic-purchase-sequences.md`](sequences/automatic-purchase-sequences.md) | 자동구매 상호작용 15개(SEQ-01~15). 트랜잭션 경계와 커밋 이후 동작 | "이 호출이 어느 트랜잭션 안이고 무엇이 밖인가"를 확인할 때 |
| [`integrations/kopis-contract.md`](integrations/kopis-contract.md) | 공연 카탈로그 원본(KOPIS) 계약. 조회 엔드포인트·필드 위치·호출 예산·속도 제한 | 공연 적재를 건드리기 전에 |
| [`integrations/web-push-contract.md`](integrations/web-push-contract.md) | 웹 푸시(VAPID) 계약. 구독·발송·404/410 구독 정리 규칙과 설정 스위치 | 웹 푸시를 건드리기 전에 |
| [`verification/kopis-openapi-2026-09-02.md`](verification/kopis-openapi-2026-09-02.md) | KOPIS OpenAPI 사전 검증 실측 기록. 기간 조회 동작·필드 위치·건수 | 적재 범위나 필드 매핑의 근거가 필요할 때 |
| [`verification/kopis-synopsis-2026-09-25.md`](verification/kopis-synopsis-2026-09-25.md) | 줄거리 출처 실측. KOPIS 필드 채움률, 소개 이미지 내용, 대체 출처 5곳, 전사 비용, 주제 검색 정확도 비교 | 줄거리·주제 검색의 근거가 필요할 때 |
| [`verification/money-and-login-checks.md`](verification/money-and-login-checks.md) | 돈·로그인·개인정보 기능 66개를 네 가지 질문(동시·응답 유실·중간 꺼짐·남의 것)으로 점검한 표. 칸마다 확인하는 테스트 이름과 막지 않는 것 | 결제·정산·환불·로그인을 바꾸기 전과 후에 |
| [`integrations/solapi-sms-contract.md`](integrations/solapi-sms-contract.md) | **알림 SMS 발송 전용** 제공자(솔라피) 계약. 인증 헤더·발송 엔드포인트·실패 규율·설정 스위치·비용 | 거래 알림 SMS 발송을 건드리기 전에 |
| [`integrations/octomo-contract.md`](integrations/octomo-contract.md) | 휴대전화 소유 확인 제공자(OCTOMO) MO 계약. 두 엔드포인트·`201` 성공·오류 매핑·호출 예산·대표번호 공유 | 휴대전화 인증이나 가입 흐름을 건드리기 전에 |
| [`integrations/toss-payments-contract.md`](integrations/toss-payments-contract.md) | 카드결제 제공자(토스페이먼츠) 검증 판정(VERDICT: PASS, 2026-09-01). 빌링키·결제승인·카드취소 계약과 SSAFY 대비 무엇이 단순화되는지 | 카드결제·자동구매 승인·환불을 구현하기 전에 |
| [`integrations/ssafy-card-payment-contract.md`](integrations/ssafy-card-payment-contract.md) | SSAFY 금융망 검증 판정(VERDICT: PASS). **카드결제·정기결제 부분은 문서에서 들어냈고 위 토스페이먼츠 계약으로 대체됐다** — 지금은 계좌 이체(판매자 정산)·1원 인증만 다룬다 | 판매자 정산 이체·1원 계좌 인증을 구현하기 전에 |
| [`integrations/ssafy-api-details.md`](integrations/ssafy-api-details.md) | 사용할 금융망 엔드포인트의 요청/응답 필드 원문 발췌 | 금융망 호출 코드를 실제로 짤 때 |
| [`integrations/ssafy-api-list.md`](integrations/ssafy-api-list.md) | 금융망 전체 API 목록(이름·URL·메서드) | 필요한 금융망 API가 존재하는지 찾을 때 |
| [`conventions/README.md`](conventions/README.md) | 개발 컨벤션 3종의 색인. Git 브랜치·커밋·PR, REST API 공통 규칙, Spring 구현 규칙 | 브랜치를 만들거나 커밋·PR을 올릴 때, 엔드포인트를 구현할 때 |
| [`superpowers/specs/2026-09-01-points-and-cancellation-penalty-design.md`](superpowers/specs/2026-09-01-points-and-cancellation-penalty-design.md) | 포인트와 판매자 취소 페널티 설계. 주문 취소 경로·포인트 잔액과 내역·정산 금액 계산의 연계 | 취소 페널티나 포인트를 건드릴 때 |
| [`superpowers/specs/2026-09-01-ticket-ocr-autofill-design.md`](superpowers/specs/2026-09-01-ticket-ocr-autofill-design.md) | 티켓 이미지에서 공연·회차·좌석을 읽어 등록 폼을 채우는 흐름. 판독 실패와 부분 판독의 처리 | 매물 등록 OCR을 구현할 때 |
| [`superpowers/plans/2026-08-26-automatic-purchase-design-artifacts.md`](superpowers/plans/2026-08-26-automatic-purchase-design-artifacts.md) | 위 설계 산출물들을 만든 작업 계획과 교차 정합 검증 절차 | 문서가 어떤 순서·기준으로 만들어졌는지 확인할 때 |
| [`superpowers/specs/2026-08-27-react-frontend-prototype-design.md`](superpowers/specs/2026-08-27-react-frontend-prototype-design.md) | React 프로토타입의 화면·라우팅·목데이터 설계 | 프론트엔드 프로토타입 작업 |
| [`superpowers/plans/2026-08-27-react-frontend-prototype.md`](superpowers/plans/2026-08-27-react-frontend-prototype.md) | 그 프로토타입의 태스크 단위 구현 계획 | 프론트엔드 프로토타입 구현 |
| [`superpowers/plans/2026-08-27-react-mobile-app-chrome.md`](superpowers/plans/2026-08-27-react-mobile-app-chrome.md) | 프로토타입 모바일(<768px) 레이아웃 복원 계획 | 모바일 레이아웃 작업 |
| [`superpowers/plans/2026-08-27-react-full-migration.md`](superpowers/plans/2026-08-27-react-full-migration.md) | 원본 시안 전체를 React로 옮긴 이관 계획 | 화면이 원본과 어긋날 때 근거를 찾을 때 |
| [`superpowers/plans/2026-08-27-react-inner-screens-mobile.md`](superpowers/plans/2026-08-27-react-inner-screens-mobile.md) | 내부 화면들의 모바일 대응 계획 | 상세·설정 계열 화면 작업 |
| [`superpowers/specs/2026-09-09-web-push-notifications-design.md`](superpowers/specs/2026-09-09-web-push-notifications-design.md) | 알림 발송 대기줄과 웹 푸시 채널 설계 | 알림 채널·발송 재시도를 건드릴 때 |
| [`superpowers/specs/2026-09-10-octomo-phone-auth-design.md`](superpowers/specs/2026-09-10-octomo-phone-auth-design.md) | 휴대전화 소유 확인을 OCTOMO MO 방식으로 옮긴 설계 | 가입·휴대전화 인증 흐름을 건드릴 때 |
| [`superpowers/specs/2026-09-14-kopis-sync-strategy-design.md`](superpowers/specs/2026-09-14-kopis-sync-strategy-design.md) | 공연 적재 전략. 발견 패스와 갱신 패스, 호출 예산 배분 | 공연 동기화 범위·주기를 바꿀 때 |
| [`superpowers/specs/2026-09-20-home-shelf-design.md`](superpowers/specs/2026-09-20-home-shelf-design.md) | 마켓 홈을 가로 선반 네 구획으로 재구성한 설계. 구획별 축과 로딩·실패 분리 | 홈 화면 구성을 건드릴 때 |
| [`superpowers/specs/2026-09-22-lastcall-endpoint-design.md`](superpowers/specs/2026-09-22-lastcall-endpoint-design.md) | 임박 공연 전용 엔드포인트(목록·달력)와 커서 설계 | 임박 공연 조회를 건드릴 때 |
| [`superpowers/specs/2026-09-22-home-shelf-fullview-design.md`](superpowers/specs/2026-09-22-home-shelf-fullview-design.md) | 홈 구획마다 전체보기 목적지를 갖추는 설계. 홈 구획 엔드포인트에 커서를 더하고 검색은 건드리지 않는다 | 구획에서 "더 보러 갈 곳"을 만들 때, 검색에 정렬·필터를 늘리고 싶어질 때 |
| [`superpowers/specs/2026-12-05-notification-mq-design.md`](superpowers/specs/2026-12-05-notification-mq-design.md) | 알림을 RabbitMQ로 보내는 설계. 왜 바꿨는지, 큐·재시도·문자 중복 방지, 버린 대안 | 알림 발송 경로를 건드릴 때 |
| `superpowers/plans/2026-09-*.md` (11개), [`2026-12-05-notification-mq.md`](superpowers/plans/2026-12-05-notification-mq.md) | 위 설계들의 구현 계획 | 그 기능이 어떤 순서로 만들어졌는지 확인할 때 |
| [`presentation/getit-deck.html`](presentation/getit-deck.html) | 중간 발표 덱. 단일 HTML이라 빌드 없이 브라우저로 연다 | 발표 자료가 필요할 때 |

에이전트가 읽는 지침은 이 지도와 별개다. 리포 전체 공통 규칙은 루트 `CLAUDE.md`에, 영역별 규칙은 그 디렉터리의 `CLAUDE.md`에 있다(`backend/CLAUDE.md`, `frontend/CLAUDE.md`). 설계 내용은 지침에 두지 않고 여기 문서들이 정본이다.

## 처음 읽는 순서

1. **전제와 개요** — `decisions/0001-production-premise.md`로 지금의 전제를 읽고, `superpowers/specs/2026-08-25-getit-design.md`로 처음 설계의 전체 그림을 훑는다.
2. **내 기능의 요구사항** — `requirements/` 에서 담당 영역 한 편을 §1(범위)과 §3(요구사항 매니페스트) 위주로 읽는다.
3. **ERD** — `erd/getit-erd.md`에서 그 기능이 건드리는 엔터티의 컬럼과 상태 전이표를 본다.
4. **내 기능의 API** — `api/` 의 해당 문서. 처음이라면 `api/trade-api.md` §1(공통 규약)을 먼저 읽는다. 모든 API 문서가 그 절을 참조하며 다시 정의하지 않는다.

**요구사항 문서가 규범(normative) 원본이다.** ERD와 API 명세는 요구사항에서 파생된 표현이며, 셋이 어긋나면 요구사항이 이긴다. 요구사항끼리 어긋나면 `decisions/`의 결정 기록을 따르고, 기록이 없으면 새로 결정해 남긴다. 반대로 컬럼 이름은 ERD가, 메서드·경로·필드명·오류코드는 API 명세가 정본이므로, 요구사항 문서를 근거로 컬럼명이나 경로를 바꾸지는 않는다.

## 이걸 하려면 어디를 보라

| 하려는 일 | 볼 곳 |
|---|---|
| 새 엔드포인트 구현 | 해당 영역 `api/*.md`의 엔드포인트 절 → `api/trade-api.md` §1(공통 규약) → 근거 요구사항 ID |
| 테이블 만들기 | `erd/getit-erd.md` §3 컬럼 카탈로그, §4 제약과 인덱스 |
| 결제 흐름 이해 | `requirements/automatic-purchase-requirements.md` §6 → `sequences/automatic-purchase-sequences.md` §2 → `integrations/ssafy-card-payment-contract.md` |
| 상태 전이 확인 | `erd/getit-erd.md` §5 상태 전이 → `requirements/escrow-order-requirements.md` §5(주문), `requirements/listing-requirements.md`(매물) |
| 오류 코드 규칙 | `requirements/escrow-order-requirements.md` §1.2 (유일한 규범 진술) → `api/trade-api.md` §1 오류 응답 형태 |
| 분쟁 처리 | `requirements/escrow-order-requirements.md` §6 → `api/order-api.md` 분쟁 엔드포인트 → `erd/getit-erd.md` `dispute`·`dispute_evidence` |
| 자동구매 동작 | `requirements/automatic-purchase-requirements.md` 전체 → `sequences/automatic-purchase-sequences.md` → `api/trade-api.md` §3 |
| 정산·환불 | `requirements/automatic-purchase-requirements.md` §8 → `sequences/automatic-purchase-sequences.md` §5 |
| 검색 필터 조합 | `requirements/search-requirements.md` → `api/search-api.md` |
| 채팅·가격제안 | `requirements/offer-chat-requirements.md` → `api/offer-chat-api.md` |

## 규칙

- **요구사항 ID가 규범 앵커다.** 형식은 `<PREFIX>-<GROUP>-<NNN>` (예: `AP-MATCH-008`, `ESCROW-STATE-006`). `<PREFIX>`가 영역, `<GROUP>`이 그 안의 주제, `<NNN>`이 3자리 일련번호다. 각 요구사항 문서는 §3 매니페스트에 규범 문장 한 줄, 인수 조건 절에 `AC-` 접두사를 붙인 같은 ID를 하나씩 갖는다. 커밋 메시지·PR·코드 주석에서 근거를 댈 때는 문서 제목이 아니라 이 ID를 쓴다.

  | PREFIX | 영역 | 문서 |
  |---|---|---|
  | `AP` | 자동구매(예약구매) | `requirements/automatic-purchase-requirements.md` |
  | `ESCROW` | 주문 생명주기·수동구매·분쟁 | `requirements/escrow-order-requirements.md` |
  | `ACC` | 회원·계정·리뷰·알림·제재 | `requirements/account-requirements.md` |
  | `LIST` | 매물·더치옥션 | `requirements/listing-requirements.md` |
  | `OFFER` | 채팅·가격제안 | `requirements/offer-chat-requirements.md` |
  | `SRCH` | 검색·검색 챗봇 | `requirements/search-requirements.md` |
  | `PERF` | 공연 카탈로그·회차 | `requirements/performance-catalog-requirements.md` |

- **`AP-*` ID는 ERD·API·시퀀스가 참조하는 고정점이다.** ID를 지우거나 번호를 재사용하지 않는다. 문장을 고칠 일이 생기면 인용처를 grep으로 찾아 같은 PR에서 함께 고친다. 다른 영역 문서가 자동구매와 겹치면 그쪽에서 "AP-*가 정본"이라고 참조한다.
- **HTTP 오류 관례는 `requirements/escrow-order-requirements.md` §1.2에만 있다.** 스키마 밖 필드는 400, 허용되지 않는 값은 422, 남의 리소스는 403, 없는 기능은 404, 상태·버전·멱등 충돌은 409. `ACC`·`LIST`·`SRCH`·`OFFER`·`PERF` 문서는 이 절을 참조할 뿐 다시 정의하지 않으며, 새 문서도 그래야 한다.
- **상태 어휘는 고정이다.** `requirements/automatic-purchase-requirements.md` §3에 고정된 값 집합이 전부이고, ERD·API·코드 어디서도 새 상태를 추가하지 않는다. enum은 DB 타입 없이 `VARCHAR`로 저장하고 애플리케이션이 검증한다.

## 문서 관례

- 500줄이 넘는 문서에는 메타데이터 블록 바로 아래 `## 목차`가 있다. API 문서의 목차는 엔드포인트까지 내려간다.
- 각 문서 첫머리의 `>` 블록이 파생 원본과 정본 관계를 밝힌다. 문서를 고치기 전에 그 줄을 먼저 읽는다.
