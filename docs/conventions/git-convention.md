# Git 브랜치·커밋·PR 컨벤션

> Jira 프로젝트 키: `S15P21B105`
>
> 원격: `https://lab.ssafy.com/s15-fintech-finance-sub1/S15P21B105.git`
>
> 기본 작업 브랜치: `develop`
>
> 병합 방식: `Squash merge`

## 1. 전체 작업 순서

모든 작업은 다음 순서로 진행한다.

```
Jira 티켓 생성
→ develop에서 작업 브랜치 생성
→ 개발 및 커밋
→ Pull Request 생성
→ 코드 리뷰
→ Squash merge
→ 작업 브랜치 삭제
```

운영 중인 서비스에 긴급한 문제가 발생한 경우에만 `master`에서 `hotfix` 브랜치를 생성한다.

`master`와 `develop`에는 직접 push하지 않는다.

### 티켓 크기

스토리 하나는 사용자가 할 수 있는 일 하나이며, 브랜치 하나와 PR 하나에 대응한다.
엔드포인트 단위로 쪼개지 않는다.

`POST /api/listings`와 그 검증 규칙 전체가 스토리 하나다.
`POST`·`PATCH`·`DELETE`를 각각 별도 스토리로 만들지 않는다.

기반 작업(스키마, 인증, 공통 오류 처리 등)은 사용자 기능이 아니므로 관심사 단위로 나눈다.

---

## 2. Branch Naming Convention

### 브랜치 종류

| 브랜치 | 용도 |
| --- | --- |
| `master` | 실제 배포 가능한 코드 |
| `develop` | 다음 배포에 포함할 작업을 모으는 브랜치 |
| `feature/*` | 새로운 기능 개발 |
| `fix/*` | 개발 중 발견된 버그 수정 |
| `refactor/*` | 기능 변경 없이 코드 구조 개선 |
| `release/*` | 배포 전 최종 확인 및 버전 준비 |
| `hotfix/*` | 운영 환경의 긴급 오류 수정 |

### 브랜치 이름 ⭐

```
<브랜치 종류>/S15P21B105-<이슈번호>-<영문-설명>
```

예시:

```
feature/S15P21B105-12-listing-search
fix/S15P21B105-15-version-conflict
refactor/S15P21B105-20-order-service
release/v1.0.0
hotfix/S15P21B105-30-payment-timeout
```

작성 규칙:

- 기능 개발은 `feat/`가 아니라 `feature/`를 사용한다.
- Jira 이슈 키는 대문자를 그대로 사용한다.
- 작업 설명은 영어 소문자와 하이픈(`-`)으로 작성한다.
- 브랜치 이름에 작업자 이름이나 닉네임을 넣지 않는다.
- 하나의 브랜치에는 하나의 작업만 포함한다.

### 일반 작업 브랜치 생성

일반 작업은 최신 `develop`에서 시작한다.

```bash
git switch develop
git pull origin develop
git switch -c feature/S15P21B105-12-listing-search
```

작업 중 `develop`의 최신 내용을 가져올 때는 다음 명령어를 사용한다.

```bash
git fetch origin
git merge origin/develop
```

기본적으로 rebase와 force push는 사용하지 않는다.

### 긴급 수정 브랜치 생성

운영 환경의 긴급 수정은 최신 `master`에서 시작한다.

```bash
git switch master
git pull origin master
git switch -c hotfix/S15P21B105-30-payment-timeout
```

---

## 3. Commit Message Convention

### 커밋 메시지 형식 ⭐

```
<타입>(<선택적 범위>): <한국어 설명>
```

예시:

```
feat(listing): 매물 등록 좌석 입력 추가
fix(order): 구매확정 version 불일치 처리 수정
refactor(payment): 카드 승인 응답 분류 로직 분리
docs: API 명세 오류코드 표 갱신
chore: 의존성 버전 업데이트
```

`listing`, `order`, `payment`, `frontend`, `market`, `mobile`처럼 변경 범위가 명확하면 괄호 안에 작성한다.

변경 범위가 명확하지 않거나 프로젝트 전체에 해당하면 생략한다.

```
docs: 프로젝트 실행 방법 수정
chore: 의존성 버전 업데이트
```

### 커밋 작성 규칙

- 타입은 영어 소문자로 작성한다.
- 설명은 한국어로 작성한다.
- 설명 끝에 마침표를 붙이지 않는다.
- 한 커밋에는 하나의 작업 목적만 담는다.
- Jira 이슈 키는 커밋 메시지에 작성하지 않는다.
- 요구사항을 근거로 댈 때는 문서 제목이 아니라 요구사항 ID(`AP-MATCH-008` 등)를 쓴다.
- `수정`, `변경`, `업데이트`처럼 내용이 불분명한 표현만 사용하지 않는다.

잘못된 예:

```
fix: 버그 수정
chore: 변경
```

좋은 예:

```
fix(order): 자동확정 이후 분쟁 접수 차단
chore: Spring Boot 버전 업데이트
```

### 커밋 타입

| 타입 | 설명 | SemVer 영향 | 예시 |
| --- | --- | --- | --- |
| `feat` | 새로운 기능 추가 | MINOR | `feat(agents): 에이전트 연장 화면 추가` |
| `fix` | 버그 수정 | PATCH | `fix(market): 마감임박 정렬 오류 수정` |
| `docs` | 문서 변경 (설계 문서, README, 주석 등) | — | `docs: 주문 API 명세 추가` |
| `style` | 코드 포맷, 세미콜론 등 (동작 변화 없음) | — | `style: 들여쓰기 통일` |
| `refactor` | 기능 변화 없는 코드 구조 개선 | — | `refactor(trade): 주문 상태 뷰 분리` |
| `test` | 테스트 코드 추가 또는 수정 | — | `test(order): 구매확정 실패 케이스 추가` |
| `chore` | 빌드 설정, 패키지 업데이트 등 잡무 | — | `chore: oxlint 설정 변경` |
| `perf` | 성능 개선 | PATCH | `perf(search): 검색 인덱스 쿼리 최적화` |
| `merge` | 브랜치 병합 커밋 | — | `merge: develop을 feature/S15P21B105-12에 반영` |
| `revert` | 이전 커밋 되돌리기 | — | `revert: feat(agents): 에이전트 연장 화면 추가` |

이 열 개가 전부다. 목록에 없는 타입은 쓰지 않는다.

`style`은 화면 디자인이나 CSS 변경을 의미하지 않는다.

```
style: 코드 포맷터 적용
```

화면 디자인이나 UI 기능을 변경한 경우에는 작업 목적에 따라 `feat` 또는 `fix`를 사용한다.

```
feat(market): 모바일 홈 카드 밀도 복원
fix(mobile): 하단 네비게이션에 가려지는 입력 포커스 수정
```

---

## 4. Pull Request Convention ⭐

### PR 제목

```
<타입>(<선택적 범위>): <한국어 설명> [S15P21B105-<이슈번호>]
```

예시:

```
feat(listing): 매물 등록 좌석 입력 추가 [S15P21B105-12]
fix(order): 구매확정 version 불일치 처리 수정 [S15P21B105-15]
docs: 주문 API 명세 추가 [S15P21B105-20]
```

PR 제목은 Squash merge 후 `master` 또는 `develop`에 남는 최종 커밋 메시지가 된다. 따라서 PR 전체 내용을 대표할 수 있도록 작성한다.

### PR 본문 템플릿 ⭐

```markdown
## 📋 관련 이슈
- JIRA: S15P21B105-12
- 근거 요구사항 ID: LIST-SEAT-001, LIST-REG-004

## 📝 작업 내용
- 매물 등록 폼에 좌석 등급·층·좌석번호 입력 추가

## 🔍 변경 사항
- `ListingService.register()`에 좌석 검증 추가
- `POST /api/listings` 요청 DTO에 `seatNumbers` 필드 추가

## ✅ 테스트 (직접 수행한 것을 적는다)
- 실행한 명령: `cd frontend && npm run test`
- 결과: 42 passed
- 로컬 확인: 매물 등록 → 상세 조회까지 수동 확인

## 📸 스크린샷 (선택)
- (자료가 없다면, 없음이라고 적는다)

## 💬 리뷰어 참고 사항
- 특별히 확인 요청할 사항을 기재
```

- PR 본문은 한국어로 작성한다.
- PR 당 **하나의 기능 또는 수정 사항**만 포함한다.
- 비밀번호, API 키, 토큰, 카드번호, 개인정보 등 민감한 정보는 첨부하지 않는다.
- 작업이 완료되지 않았다면 Draft PR로 생성할 수 있다.
- 문서를 고친 PR은 `CLAUDE.md`의 "문서 검증" 명령을 돌린 결과를 본문에 적는다.

---

## 5. 코드 리뷰와 병합

### 리뷰 의견 작성

필요에 따라 다음 접두사를 사용한다.

```
must:
병합 전에 반드시 수정해야 하는 내용

suggestion:
작성자가 판단해서 반영할 수 있는 제안

question:
코드의 의도나 동작을 확인하는 질문
```

예시:

```
must: 이 변경 요청에 version 검사가 빠져 있습니다.
```

```
suggestion: 이 로직을 별도 함수로 분리하면 읽기 쉬울 것 같습니다.
```

```
question: 이 경우 404가 아니라 403을 반환한 이유가 있을까요?
```

### 병합 조건 ⭐

다음 조건을 모두 만족해야 병합할 수 있다.

- PR 작성자 외 최소 1명이 승인해야 한다.
- 모든 `must:` 의견을 해결해야 한다.
- 해결되지 않은 리뷰 대화가 없어야 한다.
- 브랜치 충돌이 없어야 한다.
- PR 본문의 테스트 항목이 채워져 있어야 한다.

**CI는 GitHub Actions다**(`.github/workflows/ci.yml`). **`develop`·`master`로 가는 PR과 두 브랜치 push만** 돈다. **PR은 바뀐 것과 관련된 테스트만**(프론트 `vitest related`, 백엔드는 바뀐 패키지와 그것을 직접 쓰는 패키지, 느린 테스트 제외) 돌려 빨리 답하고, **develop·master push는 전체를**(프론트 3분할·빌드, 백엔드 묶음 3개, 느린 테스트 포함) 돈다. PR이 놓친 회귀는 병합 직후 push 실행이 잡으므로, **병합한 사람은 develop의 CI 결과까지 확인한다.** `docs/`·`*.md`와 테스트가 읽지 않는 파일(`Jenkinsfile`·`deploy/`·`backend/.env.example` 등, 목록은 `ci-scope.py`의 `IGNORED`)만 바꾸면 테스트를 건너뛰고, 그 밖에 `frontend/`·`backend/` 밖의 파일(워크플로 등)을 바꾸면 둘 다 전체를 돈다. 판정 규칙은 `backend/tools/ci-scope.py`에 있다. PR은 대상 브랜치와 합친 결과로 테스트하고 그 결과가 PR의 체크로 뜬다. PR 없이 push만 한 브랜치는 돌지 않으므로, **테스트를 받으려면 PR을 연다.** 재시도는 없다. 배포 단계는 없다 — 2026-11-25 GitLab에서 GitHub로 이관할 때 배포 서버가 이미 내려가 있었다. 그 전에는 Jenkins(`Jenkinsfile`)가 같은 테스트를 돌리고 develop을 개발 환경에 자동 배포, master를 승인 뒤 운영에 냈다.

**그래도 테스트를 수행한 사람이 실행한 명령과 그 결과를 PR 본문에 직접 적는다.** CI가 통과한 것과 리뷰어가 무엇을 어떻게 검증했는지 아는 것은 다르다 — 빌드 번호는 무엇이 확인됐는지 말해 주지 않고, 기록은 빌드가 정리된 뒤에도 PR에 남는다. 적혀 있지 않은 PR은 승인하지 않는다.

### 병합 방식 ⭐

모든 PR은 Squash merge한다.

여러 개의 작업 커밋은 하나의 커밋으로 합쳐지며, PR 제목이 최종 커밋 메시지가 된다.

병합이 끝나면 작업 브랜치를 삭제한다.

---

## 6. 호환되지 않는 변경

기존 API, 데이터 구조 또는 사용 방법과 호환되지 않는 변경은 반드시 표시한다. 파괴적 변경의 정의는 [rest-api-convention.md](rest-api-convention.md) §9를 따른다.

PR 또는 커밋 제목의 타입 뒤에 `!`를 붙인다.

```
feat(api)!: 주문 응답의 금액 필드 구조 변경
```

본문에는 변경 내용을 구체적으로 작성한다.

```
BREAKING CHANGE: 주문 응답의 price 필드가 unitPrice로 변경되었습니다.
```

가능하면 다음 내용도 함께 작성한다.

- 무엇이 변경되었는지
- 어떤 기능이 영향을 받는지
- 기존 코드를 어떻게 수정해야 하는지

---

## 7. 버전 규칙

정식 릴리스를 시작한 이후부터 Semantic Versioning을 적용한다.

| 변경 내용 | 버전 변경 |
| --- | --- |
| 새로운 기능 추가 | MINOR |
| 버그 수정 | PATCH |
| 성능 개선 | PATCH |
| 호환되지 않는 변경 | MAJOR |

```
1.2.3
│ │ └─ PATCH: 버그 수정 및 성능 개선
│ └─── MINOR: 하위 호환되는 기능 추가
└───── MAJOR: 호환되지 않는 변경
```

프로젝트 초기에는 PR마다 버전을 변경하지 않는다. `release/v1.0.0`과 같은 릴리스 브랜치를 실제로 운영하기 시작한 시점부터 적용한다.

---

## 8. 작업 전후 확인

### 작업 시작 전

- Jira 티켓을 생성했는지 확인한다.
- 최신 `develop`에서 브랜치를 생성한다.
- 브랜치 이름이 규칙에 맞는지 확인한다.
- 담당 영역의 `docs/api/`·`docs/requirements/` 문서를 읽었는지 확인한다.

### PR 생성 전

- 하나의 작업 목적만 포함했는지 확인한다.
- 디버깅 코드를 제거한다.
- 불필요한 주석을 제거한다.
- 테스트를 수행하고 실행 명령과 결과를 본문에 적는다.
- **구현이 문서와 달라졌으면 같은 PR에서 문서를 고친다.** 요청·응답과 오류 코드는 `docs/api/`, 컬럼·제약·상태 전이는 `docs/erd/getit-erd.md`, 규칙 자체가 바뀌었으면 `docs/requirements/`와 그 `AC-` 행이다.
- 최신 `develop`을 반영한다.
- Jira 티켓 상태를 업데이트한다.
- 민감정보가 포함되지 않았는지 확인한다.

### 병합 전

- 작성자 외 1명 이상의 승인을 받는다.
- 모든 `must:` 의견을 해결한다.
- 모든 리뷰 대화를 해결한다.
- 충돌이 없는지 확인한다.
- 테스트 기록이 본문에 남아 있는지 확인한다.

---

## 빠른 예시

```
브랜치
feature/S15P21B105-12-listing-search

커밋
feat(listing): 매물 검색 필터 조합 추가

PR 제목
feat(listing): 매물 검색 필터 조합 추가 [S15P21B105-12]

호환되지 않는 변경
feat(api)!: 주문 응답의 금액 필드 구조 변경
```
