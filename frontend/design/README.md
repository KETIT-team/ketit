# KETIT 공통 UI — S15P21B105-62

디자인 기준은 이 폴더의 `prototype_04_lastcall.html`이다. 사용자 첨부본을 보존한 참조 파일이며 Vite 배포에는 포함하지 않는다. 기능·상태·필드는 `docs/requirements/`, `docs/api/`를 따른다.

## 담당 경계

- #62: 디자인 토큰, 브랜드, 앱 레이아웃, 메뉴·푸터, 버튼·입력·모달과 기존 비동기/빈 상태 재사용.
- #91: 메인 본문·인기차트. 현재 마켓/API 연동은 보존했다.
- #92: `/lastcall` 본문과 달력/리스트. #62에서는 실제 데이터가 없는 준비 안내와 검색 연결만 제공한다.
- #93: 홈 더치 목록.

## 사용법

- `features/common/Button`: 기본 검정 버튼. `variant="accent"`는 시안의 초록 강조 행동, `secondary`는 흰 배경. `busy`는 중복 클릭을 막는다. 링크는 `buttonStyles.ts`의 `buttonClass()`를 사용한다.
- `features/common/TextField`: label, hint, error를 입력과 연결한다. 표준 input 속성을 그대로 전달한다.
- `features/common/Modal`: open/onClose/title/children. Radix Dialog가 배경 상호작용 차단·Escape·포커스 복귀를 제공한다. 제출 성공 여부는 호출자가 판단하고 open을 변경한다.
- 기존 `features/common/AsyncState`의 LoadingState/ErrorState/FieldErrors와 `features/my/ui`의 EmptyNote/Badge를 계속 사용한다. 오류 상태를 중복 정의하지 않는다.
- 기존 `market/SearchField`, `TicketTear`를 계속 사용한다. `CategoryTabs`는 목업 검색 전용이다.

## 화면 규칙

- 헤더·백바·하단 탭과 진입점은 `src/AppShell/README.md`를 따른다.
- 색상과 반경은 index.css의 Tailwind 토큰을 사용한다. 보조 텍스트는 가독성을 위해 원본보다 어둡게 조정했다.
- 기본 화면은 첨부본의 밝은 테마다. 다크 테마나 별도 모션은 이 작업에 추가하지 않는다.
- 360/393px, 데스크톱에서 스크롤·고정 메뉴·모달 포커스 트랩은 실제 브라우저 검토 대상이다. jsdom 검증은 레이아웃이나 네이티브 포커스 트랩 검증을 대체하지 않는다.

## 검증 기록

- `npm run lint`: 오류 없음, 기존 Fast Refresh 경고 3건.
- `npm run build`: 통과.
- 변경 영향 테스트: `npm test -- src/AppShell/AppShell.test.tsx src/features/common/CommonUI.test.tsx src/pages/LastcallPage.test.tsx --maxWorkers=1 --reporter=dot` — 54개 통과.
- 전체 회귀 테스트: `npm test -- --maxWorkers=1 --reporter=dot` — 21개 파일, 295개 테스트 통과. 기본 병렬 실행은 로컬 메모리 부족으로 중단되어 단일 worker로 검증했다.
- 브라우저 자동 연결이 Page.navigate 시간 초과로 실패했다. 360/393px 및 데스크톱 시각 검증과 네이티브 모달 포커스 트랩은 미검증이다.
- 요구사항/API/ERD의 기능 계약은 변경하지 않았다.
- 문서 검증: 요구사항 7개 문서의 매니페스트/AC 불일치 0건, API 경로 중복 0건. 금지어 검색은 기존 계획 문서의 검증 명령 자체 2행만 검출했다. `git diff --check` 통과.
