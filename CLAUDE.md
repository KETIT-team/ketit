# GETIT

티켓 중고거래 플랫폼. 일반거래 · 더치옥션 · 조건 기반 자동결제 · 검색 챗봇.

**상시 운영하는 서비스를 전제로 만든다.** 앱 서버 두 대 이상, 상시 배포와 관측, 다시 잴 수 있는 측정이 기준이다. 방식을 고를 때는 `docs/decisions/0001-production-premise.md`의 "고르는 기준" 넷을 채운다.

리포는 다섯 부분이다. **`docs/`가 설계 산출물, `backend/`가 Spring Boot 백엔드(Java 21), `frontend/`가 React 프론트엔드, `.github/workflows/`가 CI, `deploy/`+`Jenkinsfile`이 옛 배포 절차다.** 백엔드는 자동구매·주문·계정·매물·검색·채팅·알림을 아우르는 도메인 패키지와 테스트가 이미 갖춰져 있다 — "백엔드 코드는 아직 없다"는 더 이상 사실이 아니다. 프론트엔드는 목업과 실제 API 호출을 스위치 하나로 오가며, 배포본은 실제 API로 빌드된다. 스테이지 2(PWA 전환)는 아직 착수하지 않았다 — `public/sw.js`는 웹 푸시용이고 매니페스트는 없다.

**사용자에게 보이는 브랜드 이름은 `KETIT`다.** `GETIT`은 리포·패키지(`com.getit`)·설정 prefix(`getit.*`)·DB 이름에 남은 내부 이름이다. 화면 문구·`<title>`·워드마크에 `GETIT`을 새로 쓰지 않는다. 휴대전화 인증 문자 본문(`GETIT 482913`)은 OCTOMO 대표번호에 등록된 값이라 예외다.

## 프로젝트 구조

```text
docs/         설계 산출물
backend/      Spring Boot 백엔드(Java 21). 지침은 backend/CLAUDE.md
frontend/     React 프론트엔드. 지침은 frontend/CLAUDE.md
deploy/       배포 compose(mysql·rabbitmq·backend 등)·nginx·Jenkins 기동·백업. 실제 값(.env·.env.dev)과 web/·backup-data/는 추적하지 않는다. 서버가 내려가 지금은 쓰지 않는다
.github/      GitHub Actions CI(아래 "브랜치·커밋·PR")
Jenkinsfile   옛 배포 파이프라인. 서버가 내려가 지금은 돌지 않는다
getit.html    최초 시안. **프론트의 현재 기준은 frontend/design/prototype_04_lastcall.html이다**
assets/       시안·문서용 이미지
.agents/      에이전트 스킬. skills/ 아래만 추적한다(skills-lock.json이 출처·해시)
tmp/          로컬 임시 작업 산출물. Git 추적 제외 — 검색·grep에서도 제외한다
```

**`tmp/`는 `.gitignore`로 추적에서 제외한다.** 임시 이미지와 도구의 `node_modules`가 커밋되어 검색 결과를 오염시킨 전례가 있다. 소스 검색은 `git ls-files` 기반으로 찾거나 이 경로를 제외하고, 임시 산출물을 다시 커밋하지 않는다.

**소스 트리 안의 `README.md`는 그 패키지·기능의 지침이다.** 건드리기 전에 읽는다 — `backend/src/main/java/com/getit/{search,offer,listing/ocr}/README.md`, `frontend/src/features/{admin-disputes,admin-review,chat,home-dutch,offers,points,profile,reviews}/README.md`, `frontend/src/payments/README.md`, `frontend/src/features/common/{MOBILE_UI,FileAttachment}.md`.

## 영역별 지침

에이전트는 작업하는 디렉터리의 `CLAUDE.md`를 함께 읽는다. 루트인 이 파일에는 리포 전체에 공통인 것만 둔다.

| 경로 | 다루는 것 |
|---|---|
| `backend/CLAUDE.md` | 실행 명령, 패키지 구조, 트랜잭션 규약, 테스트 실행 방법(로컬 Docker) |
| `frontend/CLAUDE.md` | 실행 명령, 화면 구조, 공유 컴포넌트, 디자인 규칙 |

AI 전용 디렉터리는 없고 앞으로도 만들 계획이 없다. 모델 호출은 백엔드 도메인 패키지 안에 들어 있다 — 검색 챗봇은 `com.getit.search.OpenAiSearchClient`, 티켓 OCR은 `com.getit.listing.ocr.OpenAiTicketReader`이고, 둘 다 SSAFY GMS 프록시를 거친 OpenAI Responses API를 쓴다(키 형식 `S15P22B105-<uuid>`, 기본 모델 `gpt-5.4-mini`). 키가 없으면 챗봇은 원문 전체를 검색어로 쓰는 대체 경로로 물러난다. 설정의 정본은 `backend/.env.example`이다.

## 문서 구조

**`docs/README.md`가 진입점이다. 새 작업 전에 그걸 먼저 읽는다.** 문서 전체 지도와 각 문서의 규모는 거기 있고, 여기서는 다시 쓰지 않는다 — 숫자를 두 곳에 적으면 반드시 갈라진다.

어디가 무엇의 정본인지만 적는다.

| 경로 | 무엇의 정본인가 |
|---|---|
| `docs/decisions/` | 전제와 큰 결정, 그 이유. 요구사항끼리 충돌하면 여기를 따른다 |
| `docs/superpowers/specs/2026-08-25-getit-design.md` | 2026-08-25의 최초 설계 기록. 배경을 볼 때 읽는다 |
| `docs/requirements/` | **규범 원본.** 규칙이 바뀌면 여기부터 고친다. API·ERD는 여기서 파생된다 |
| `docs/erd/getit-erd.md` | 컬럼 이름의 유일한 정본. 제약·인덱스·상태 전이표 |
| `docs/api/` | 메서드·경로·필드명·오류코드의 정본. 공통 규약은 `docs/api/trade-api.md` §1. `*-review-table.md`는 검토용 부속 |
| `docs/sequences/` | 트랜잭션 경계 — 무엇이 TX 안이고 무엇이 밖인가 |
| `docs/integrations/` | 외부 제공자 계약. 카드결제·환불은 토스페이먼츠, 계좌 이체·1원 인증은 SSAFY 금융망 |
| `docs/conventions/` | 브랜치·REST·Spring 규칙의 정본 |
| `docs/verification/` | 확인한 기록. 외부 API 실측(KOPIS)과 돈·로그인 점검표(`money-and-login-checks.md` — 이 기능을 바꾸면 그 행도 고친다) |
| `docs/presentation/` | 발표 자료 |

세 축이 어긋나면 **요구사항이 이긴다.** 단 컬럼 이름은 ERD가, 메서드·경로·필드명·오류코드는 API 명세가 정본이므로, 요구사항을 근거로 컬럼명이나 경로를 바꾸지는 않는다.

## 반드시 지킬 것

문서를 수정하기 전에 아래를 확인한다. 어긴 변경은 되돌려야 한다.

**구현이 문서와 달라지면 같은 PR에서 문서를 고친다.** 요구사항을 고치면 그 `AC-` 행과, 그 ID를 인용하는 ERD·API·시퀀스도 함께 고친다(인용처는 grep으로 찾는다).

**요구사항 ID가 규범 앵커다.** 형식은 `<접두사>-<그룹>-<번호>`. 접두사는 `ACC`(계정) `PERF`(공연) `LIST`(매물) `SRCH`(검색·챗봇) `OFFER`(채팅·가격제안) `ESCROW`(주문·분쟁) `AP`(자동구매). API·ERD·시퀀스는 이 ID를 인용하고 규칙을 다른 말로 다시 쓰지 않는다 — 같은 규칙이 두 곳에 있으면 반드시 갈라진다.

**매니페스트 ID 하나당 인수조건 행 하나.** 요구사항을 추가·삭제하면 `AC-` 행도 같이 움직여야 한다. 삭제한 ID의 번호는 재사용하지 않는다.

**상태 어휘는 고정이며 확장 금지.** 새 상태가 필요해 보이면 대개 설계가 틀린 것이다. 매물 소프트 삭제를 `SUSPENDED_BY_POLICY`로 처리하려다 `deleted_at` 컬럼으로 바꾼 전례가 있다.

값 목록은 여기 적지 않는다 — 베껴 두면 갈라진다. 정본은 셋이다.

| 대상 | 정본 |
|---|---|
| `listing` `agent` `payment` `payment_method` `order` `settlement` `refund` `financial_operation` `seller_status` | `docs/requirements/automatic-purchase-requirements.md` §3 |
| `price_offer` | `docs/requirements/offer-chat-requirements.md` (`OFFER-OFFER-011`) |
| 전 엔터티의 컬럼별 허용값 | `docs/erd/getit-erd.md` §3 |

거래방식·좌석유형·분쟁 사유 같은 고정 값은 같은 문서 §3.2에 있다.

**HTTP 오류 규약** — `docs/requirements/escrow-order-requirements.md` §1.2가 정본. 스키마에 없는 필드 **400**, 값 부적합 **422**, 타인 소유 리소스 **403**(존재 은닉 안 함), 없는 기능 **404**, 상태·버전·멱등 충돌 **409**.

**카드결제는 토스페이먼츠, 계좌·정산은 SSAFY 금융망이다(2026-09-01부터).** 자동구매 승인·수동구매·가격제안 결제·환불은 전부 토스페이먼츠를 쓴다. 판매자 정산 이체와 1원 계좌 인증만 SSAFY 금융망에 남는다.

**환불은 카드 결제 취소다.** 원 결제의 `paymentKey`만 있으면 되고 카드 원문은 필요 없다. 예전엔 SSAFY 카드 취소 API의 3중 제약 때문에 계좌 이체로 재설계했었는데, 그 제약이 토스페이먼츠엔 없어서 다시 카드 취소로 되돌린 것이다. 그러니 문서 어디든 환불이 "계좌 이체"나 "구매자 인증 계좌"로 등장하면 그건 결함이다. 판매자에게 나가는 정산은 이 규칙과 무관하며 여전히 계좌 이체다. 근거: `docs/integrations/toss-payments-contract.md`.

**외부 호출 전에 마커를 커밋한다 — 단, 어떤 마커인지는 제공자마다 다르다.** 토스페이먼츠(카드결제·환불) 쪽은 간단하다. `Idempotency-Key`가 진짜 멱등성을 보장하므로, 재시도마다 같은 `provider_idempotency_key`만 재사용하면 끝난다. SSAFY 금융망(정산 이체·1원 인증) 쪽은 이 보장이 없다. 그래서 여전히 `financial_operation` 마커(`PREPARED→STARTED`)를 커밋하고 조회 기반으로 복구해야 한다. `financial_operation` 테이블 자체도 이제 SSAFY 대상(`SETTLEMENT`·`LINKED_ACCOUNT`)에만 쓰인다.

## 문서 검증

문서를 고친 뒤 돌린다. 전부 통과해야 한다.

```bash
# 매니페스트 ID == 인수조건 행. dup은 같은 ID가 두 번 적힌 행 수다 — 둘 다 0이어야 한다
for f in docs/requirements/*.md; do
  awk -F'|' -v F="$f" '
    $2 ~ /^ [A-Z]+-[A-Z]+-[0-9][0-9][0-9] $/ { id=$2; gsub(/^ | $/,"",id); m[id]++ }
    $2 ~ /^ AC-[A-Z]+-[A-Z]+-[0-9][0-9][0-9] $/ { id=$2; gsub(/^ AC-| $/,"",id); a[id]++ }
    END { d=0; for(i in m) if(!(i in a)) d++; for(i in a) if(!(i in m)) d++;
          dup=0; for(i in m) if(m[i]>1) dup++; for(i in a) if(a[i]>1) dup++;
          printf "%-50s %d/%d mismatch=%d dup=%d\n", F, length(m), length(a), d, dup }' "$f"
done

# 엔드포인트 경로 중복
grep -hoE '^### (GET|POST|PATCH|PUT|DELETE) /api/[^ ]*' docs/api/*.md | sort | uniq -d


# 금지어
grep -rnE 'TB[D]|TO[D]O|미정|추후 결정' docs/

# 명세와 구현 대조. "코드에만 있음"이 비어 있어야 한다
python3 backend/tools/api-diff.py

# 돈·로그인 점검표에 적은 테스트가 실제로 있는지
python3 backend/tools/check-test-names.py
```

표 셀 안의 `|`는 `\|`로 이스케이프한다 — 안 하면 GFM이 열을 쪼개 뒷열이 사라진다.

`api-diff.py`는 `docs/api/*.md`의 `### METHOD /api/...`와 컨트롤러 매핑을 맞춘다(경로 변수 이름은 무시). **"문서에만 있음"은 아직 구현하지 않은 것이라 정상이고, "명세 없음"이 계약이 갈라진 지점이다 — 거기가 0이어야 한다.** 2026-12-22 기준 일치 122 · 미구현 0 · 명세 없음 0.

## 브랜치·커밋·PR

정본은 `docs/conventions/git-convention.md`다. 아래는 매번 쓰는 것만 옮겨 둔 요약이며, 어긋나면 정본이 이긴다.

```text
브랜치   feature/S15P21B105-<이슈번호>-<영문-설명>     기능은 feat/ 가 아니라 feature/
         fix/ refactor/ release/ hotfix/ chore/ 도 같은 형식
PR 제목  <타입>(<범위>): <한국어 설명> [S15P21B105-<번호>]
병합     Squash · 작성자 외 승인 1명 이상 · must: 전부 해결
```

**리포는 GitHub `KETIT-team/ketit`(비공개)이다.** 2026-11-25에 GitLab에서 `YonghoBae/ketit`로 이관했고, 2026-12-18에 팀 리포로 옮겼다. `origin`이 GitHub이고, 옛 SSAFY GitLab은 remote `gitlab`으로 남아 있지만 쓰지 않는다. `master`와 `develop`에는 직접 push하지 않는다. 작업은 브랜치로 올려 `develop` 반영은 PR로 한다. 이관 전 기록에 나오는 "MR !번호"는 GitLab 머지 리퀘스트다.

**CI는 GitHub Actions(`.github/workflows/ci.yml`)다.** develop·master로 가는 PR과 두 브랜치 push에서 돈다. **두 단계다.** PR은 바뀐 것과 관련된 테스트만 돈다 — 프론트는 `vitest related`, 백엔드는 바뀐 패키지와 그것을 직접 쓰는 패키지(`-PtestPackages`)이고, 느린 테스트(`@Tag("slow")`)는 뺀다. develop·master push는 전체를 돈다 — 프론트 테스트 3분할·빌드(node 22)와 백엔드 테스트 묶음 3개(`-PtestGroup`, temurin 21, Testcontainers)를 잡 여러 개로 동시에. PR이 놓친 회귀는 병합 직후 push 실행이 잡는다. 무엇을 돌릴지는 `backend/tools/ci-scope.py`가 정한다(`docs/`·`*.md`와 테스트가 읽지 않는 파일(`Jenkinsfile`·`deploy/`·`backend/.env.example` 등, 목록은 `IGNORED`)만 바꾸면 아무것도 안 돌고, 그 밖에 `frontend/`·`backend/` 밖의 파일이나 백엔드 `common`·`contract`·리소스·빌드 파일을 바꾸면 그쪽 전체를 돈다). **PR 없이 push만 한 작업 브랜치는 돌지 않는다** — 브랜치를 여러 개 동시에 올려도 실행 시간을 쓰지 않게 하려는 것이다. 재시도는 두지 않는다 — 플래키를 재시도로 덮으면 진짜 회귀도 같이 덮인다.

**배포는 지금 없다.** 배포 서버(`j15b105.p.ssafy.io`)가 내려가 있다. `Jenkinsfile`·`deploy/`·`deploy/jenkins/`는 그 서버에서 쓰던 절차로 남겨 둔다 — develop은 개발 환경(`:8443`, `compose -p getit-dev`)에 자동 배포하고, master는 사람이 승인한 뒤 운영(`compose -p deploy`)에 냈다. 서버를 다시 세운다면 **`-p`를 빼거나 운영 프로젝트 이름(`deploy`)을 바꾸지 않는다** — compose가 빈 볼륨을 새로 만들어 운영 데이터가 사라진 것처럼 보인 전례가 있다.

**서버를 다시 세우면 배포는 백업부터 한다.** `Jenkinsfile`은 컨테이너를 바꾸기 직전에 DB와 업로드 파일을 백업하고, 실패하면 배포하지 않는다. 매일 새벽 백업도 따로 돈다. 되돌리는 순서는 `deploy/backup/README.md`가 정본이다 — **DB를 되돌려도 은행·카드사 기록은 그대로라, 스케줄러를 끈 채 켜고 나간 돈부터 맞춘다.**

**그래도 테스트 결과는 PR 본문에 직접 적는다.** CI가 도는 것과 리뷰어가 무엇이 검증됐는지 아는 것은 다르다. 적혀 있지 않은 PR은 승인하지 않는다.

Conventional Commits. 타입은 `feat` `fix` `docs` `style` `refactor` `test` `chore` `perf` `merge` `revert` 열 개뿐이다. 설명은 한국어로 쓰고 끝에 마침표를 붙이지 않는다. 스코프는 `(frontend)` `(market)` `(trade)` `(search)`처럼 영역을 적는다. `style`은 CSS가 아니라 코드 포맷이며, 화면 변경은 `feat`나 `fix`다.

```
feat(market): 매물 카드를 티켓 형태로 — 마켓 · 검색 · MY 목록
fix(search): 검색 전에 검색 결과를 그리지 않는다
docs: add API specs for the six remaining feature areas
```

**본문에 왜 그렇게 했는지와 실측값을 남긴다.** 무엇을 바꿨는지는 diff가 이미 말한다. 요구사항을 근거로 댈 때는 문서 제목이 아니라 요구사항 ID(`AP-MATCH-008` 등)를 쓴다. Jira 이슈 키는 커밋 메시지에 쓰지 않는다 — PR 제목에만 붙인다.
