# 공용 컴포넌트

무엇이 있는지는 `frontend/CLAUDE.md`의 표에서 찾는다. 여기는 쓰는 법이다. 모바일 규칙은 `MOBILE_UI.md`, 첨부는 `FileAttachment.md`에 있다.

## 고르는 칸

- 선택지가 짧고 라벨이 한 단어면 `ChoiceChips`를 쓴다. 여러 개를 고르면 `multiple`을 준다. 칩 모양만 필요하면 `choiceChipStyles`의 `chipClass`를 쓴다.
- 선택지가 길거나 마스킹된 카드번호 같은 부가 정보가 붙으면 `OptionPicker`를 쓴다.
- 그 밖에 시트로 고르는 칸은 `PickerField`에 시트 내용을 넘겨 만든다. 날짜와 시각은 `sell/sellControls`의 `DatePicker`와 `TimePicker`를 넣는다.
- `PickerField`의 라벨을 화면에 따로 그리면 그 라벨의 id를 `labelledBy`로 준다. `aria-label`만 주면 버튼 글자를 덮어써 고른 값이 읽히지 않는다.
- 카드를 가로로 넘기는 묶음은 `Carousel`을 쓴다. 탭이나 칩처럼 고르는 줄은 평범한 가로 스크롤로 둔다. `Carousel`에 넣으면 드래그가 누르기를 삼킨다.

## 입력 칸

- `TextField`는 오류가 있으면 힌트를 숨기고 `aria-describedby`도 보이는 쪽만 가리킨다. 힌트와 오류를 따로 그리지 않는다.
- 서버의 필드 오류는 `AsyncState`의 `FieldErrors`로 그린다. 새 필드의 한국어 이름은 `fieldLabels`에 더하고, 화면별 `labels`는 다르게 불러야 할 때만 쓴다. 사전에 없는 필드는 메시지만 나온다.
- 수백 자를 치는 칸에는 `CharCounter`를 붙인다. **글자 수는 `value.length`(UTF-16)로 센다.** 서버의 `@Size`와 같은 기준이다. 코드포인트로 세면 이모지가 든 값을 화면은 통과시키고 서버가 거절한다.
- 단위까지 적기 쉬운 칸은 `withoutUnit`으로 뗀 값을 권한다(`A구역` → `‘A’로 적을까요?`). 저절로 떼지 않는다. `가구역`처럼 단위까지가 이름인 표기도 있다.

## 확인창

- 로그아웃은 MY와 데스크톱 헤더 모두 `LogoutConfirmModal`로 묻는다.
- 요청 중에는 Escape와 배경으로 닫히지 않게 한다.
- 확인하면 연 버튼이 사라지는 화면은 `Modal`의 `returnFocus`로 다음 포커스 자리를 준다. 없으면 포커스가 `body`로 떨어진다.
