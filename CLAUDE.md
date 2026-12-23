# KETIT

티켓 중고거래 플랫폼. 일반거래 · 더치옥션 · 조건 기반 자동결제 · 검색 챗봇.

**상시 운영하는 서비스를 전제로 만든다.** 앱 서버 두 대 이상, 상시 배포와 관측, 다시 잴 수 있는 측정이 기준이다. 방식을 고를 때는 `docs/decisions/0001-production-premise.md`의 "고르는 기준" 넷을 채운다.

**화면에 보이는 이름은 `KETIT`이다.** `GETIT`은 패키지(`com.getit`), 설정 prefix(`getit.*`), DB 이름에 쓰는 내부 이름이다. 휴대전화 인증 문자 본문(`GETIT 482913`)은 OCTOMO에 등록된 값이라 그대로 쓴다.

## 일하는 방식

- 문제를 고칠 때는 그 코드를 호출하는 곳을 모두 확인하고 공통 원인을 고친다.
- 새로 만들기 전에 기존 코드, 표준 기능, 설치된 라이브러리 순서로 찾는다.
- 추상화는 쓰는 곳이 둘 이상일 때 만든다.
- 단순한 방식을 고르면 견디는 규모와 그다음 방법을 코드 주석이나 문서에 숫자로 적는다.
- 문서나 PR에 숫자를 남기는 측정은 저장소에 있는 도구로 한다. 없으면 도구를 먼저 저장소에 넣는다.
- 코드를 바꿔 문서와 달라지면 같은 PR에서 문서를 고친다.

## 어디에 무엇이 있나

| 경로 | 내용 |
|---|---|
| `backend/` | Spring Boot 백엔드(Java 21). 지침은 `backend/CLAUDE.md` |
| `frontend/` | React 프론트엔드. 지침은 `frontend/CLAUDE.md` |
| `docs/` | 설계 문서. **`docs/README.md`부터 읽는다** |
| `.github/workflows/ci.yml` | CI. 무엇을 돌릴지는 `backend/tools/ci-scope.py`가 정한다 |
| `deploy/`, `Jenkinsfile` | 교육용 서버에서 쓰던 배포 절차. 지금 도는 배포 환경은 없다 |
| `tmp/` | 로컬 작업물. Git이 추적하지 않는다. 검색할 때 뺀다 |

**소스 폴더 안의 `README.md`는 그 기능의 지침이다.** 그 폴더를 고치기 전에 읽는다.

AI 모델을 부르는 코드는 쓰는 기능의 패키지에 둔다(`search`, `listing/ocr`).

## 문서의 정본

| 정하는 것 | 정본 |
|---|---|
| 전제와 큰 결정. 요구사항끼리 어긋날 때 | `docs/decisions/` |
| 기능의 규칙 | `docs/requirements/` |
| 컬럼 이름, 제약, 인덱스, 상태 전이 | `docs/erd/getit-erd.md` |
| 메서드, 경로, 필드명, 오류 코드 | `docs/api/` (공통 규약은 `trade-api.md` §1) |
| 트랜잭션의 안과 밖 | `docs/sequences/` |
| 외부 제공자 계약 | `docs/integrations/` |
| 브랜치, REST, Spring 규칙 | `docs/conventions/` |
| 돈과 로그인 기능의 점검 결과 | `docs/verification/money-and-login-checks.md` |

규칙을 바꿀 때는 요구사항부터 고치고, 그 ID를 인용하는 `AC-` 행, ERD, API, 시퀀스를 grep으로 찾아 함께 고친다.

- **요구사항은 ID로 인용한다**(`AP-MATCH-008`). 같은 규칙을 다른 문서에 풀어 쓰면 둘이 어긋난다.
- **요구사항 ID 하나에 `AC-` 행 하나를 둔다.** 지운 ID의 번호는 다시 쓰지 않는다.
- **상태값은 정해진 집합에서 고른다.** 정본은 `automatic-purchase-requirements.md` §3, `price_offer`는 `OFFER-OFFER-011`, 컬럼별 허용값은 ERD §3이다. 새 상태가 필요해 보이면 컬럼으로 표현할 수 있는지 먼저 본다(소프트 삭제는 `deleted_at`).
- **HTTP 오류는 `escrow-order-requirements.md` §1.2를 따른다.** 스키마에 없는 필드 400, 값 부적합 422, 남의 리소스 403, 없는 기능 404, 상태·버전·멱등 충돌 409.

## 돈

- **카드 결제와 환불은 토스페이먼츠다.** 환불은 원 결제의 `paymentKey`로 하는 카드 결제 취소다. 재시도할 때는 같은 `provider_idempotency_key`를 다시 쓴다.
- **판매자 정산 이체와 1원 계좌 인증은 SSAFY 금융망이다.** 멱등키가 없어 두 번 부르면 돈이 두 번 나간다. 부르기 전에 `financial_operation` 마커(`PREPARED→STARTED`)를 커밋하고, 결과를 모르면 이력 조회로 확인한다.
- **돈이나 로그인 코드를 고치면 점검표의 그 행도 고친다.**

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

# 명세와 구현 대조. "명세 없음"이 0이어야 한다
python3 backend/tools/api-diff.py

# 돈·로그인 점검표에 적은 테스트가 실제로 있는지
python3 backend/tools/check-test-names.py
```

`api-diff.py`의 "문서에만 있음"은 아직 구현하지 않은 API다. 표 셀 안의 `|`는 `\|`로 적는다.

## 브랜치·커밋·PR

정본은 `docs/conventions/git-convention.md`다.

- 원격 저장소는 GitHub `KETIT-team/ketit`(비공개)이다. `develop`에서 브랜치를 만들고 PR로 합친다. `master`와 `develop`의 변경은 모두 PR을 거친다.
- 커밋과 PR 제목은 `<타입>(<범위>): <한국어 설명>`이고 끝에 마침표를 붙이지 않는다. 타입은 `feat` `fix` `docs` `style` `refactor` `test` `chore` `perf` `merge` `revert`다. 화면 변경은 `feat`나 `fix`, `style`은 코드 포맷이다.
- 커밋 본문에는 왜 그렇게 했는지와 잰 값을 적는다.
- **PR 본문에 직접 돌린 명령과 결과를 적는다.** 적혀 있어야 승인한다. CI는 PR에서 관련 테스트만, 병합한 뒤 전체를 돌리므로 병합한 사람이 `develop`의 결과까지 본다.
- CI가 실패하면 원인을 고친다. 자동 재시도를 넣으면 실제 회귀가 가려진다.

## 배포 절차를 다시 쓸 때

- **compose 프로젝트 이름(`-p deploy`, `-p getit-dev`)을 바꾸거나 빼지 않는다.** compose가 빈 볼륨을 새로 만들어 운영 데이터가 사라진 것처럼 보인다.
- **배포 직전에 백업하고, 백업이 실패하면 배포를 멈춘다.** 되돌리는 순서는 `deploy/backup/README.md`에 있다. DB를 되돌려도 은행과 카드사 기록은 그대로이므로, 스케줄러를 끈 채 켜고 나간 돈부터 맞춘다.
