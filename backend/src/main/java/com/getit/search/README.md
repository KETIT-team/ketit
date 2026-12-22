# 매물 검색과 검색 전용 챗봇

Jira: S15P21B105-56(검색·필터 옵션), S15P21B105-57(챗봇). 근거: SRCH-FLT-001~009, SRCH-OPT-001~006, SRCH-BOT-001~019, search-api.md.

## 챗봇 `POST /api/search/chat`

`GETIT_SEARCH_OPENAI_API_KEY`를 backend/.env에 설정한다. 키가 없으면 모델을 호출하지 않고 §5.6 대체 경로(원문 전체를 검색어로 조회, `fallback.reason = MODEL_API_ERROR`)로 200을 반환한다. 테스트는 로컬 HTTP 서버와 모의 응답만 사용한다.

OpenAI Responses API의 Strict Structured Outputs를 설정된 모델에 한 번 호출한다. 엔드포인트와 모델은 `backend/.env.example`의 환경 변수이고 기본값은 SSAFY GMS 프록시와 `gpt-5.4-mini`다. 6초 제한·재시도 없음·store=false다. 프롬프트에는 사용자 문장, `Asia/Seoul` 현재 시각, 열아홉 슬롯 스키마(와 지금 있는 값 목록)만 들어가고 도구·DB 접근은 주지 않는다. 원문과 모델 응답은 메모리에만 있다가 응답 후 버려지며 로그에도 남기지 않는다.

서버 대조(SRCH-BOT-007)는 공연·회차·등급·거래방식 네 가지다. `performanceQuery`는 저장된 공연 제목에 부분 일치해야 하고, `dateFrom`·`dateTo`·`time`은 그 조건에 맞는 `performance_session`이 있어야 하며(시간대만 안 맞으면 `time`만 빼고, 날짜부터 없으면 날짜 범위와 시간대를 함께 뺀다), `seatGrades`·`deliveryMethods`는 유통 중인 매물이 실제로 가진 값이어야 한다. 없으면 그 조건만 빼고 `unresolvedValues`에 넣는다. 좌석유형·정렬은 enum이라 스키마 검증이 곧 대조다.

대체 경로가 원문 전체(1–200자)를 검색어로 돌려주므로 `GET /api/search/listings`의 `keyword` 상한도 200자다. 그래야 응답의 `filters`를 그대로 다음 요청에 실을 수 있다.

`unsupportedExpressions[].reason`은 서버가 표현 문자열로 가른다. 금액이 있으면 `PRICE_CEILING`, 자동구매·등록·결제·상담·삭제 같은 검색 밖 요청이면 `OUT_OF_SCOPE`, 나머지는 `NO_CRITERION`이다. 스키마에 사유 키를 더하지 않은 이유는 슬롯 고정(SRCH-BOT-005) 때문이다.

사용자당 분당 10회 제한은 단일 앱 인스턴스의 메모리 이동 창이다. 다중 인스턴스로 배포할 때에는 공유 제한 저장소가 필요하다.

공식 API 근거: [Structured Outputs](https://developers.openai.com/api/docs/guides/structured-outputs).

## 주제 검색 (SRCH-BOT-022~024, search-api.md §5.8)

"애절한 사랑 이야기"처럼 줄거리·분위기를 말하면 `themeQuery` 슬롯에 담기고, `ThemeResolver`가 공연 최대 30개로 확정해 `performanceIds` 필터와 `주제 · …` 칩으로 돌려준다. 다음 페이지·칩 수정은 그 필터로 `GET /api/search/listings`를 부르며 모델을 다시 부르지 않는다.

- **슬롯 호출 뒤에 돈다(SRCH-BOT-024).** 확실한 조건으로 매물 있는 공연을 먼저 모으고, 40개 이하면 전부, 넘으면 주제어만 임베딩해 줄거리·소개·제목 묶음별 후보를 뽑아 `OpenAiSearchClient.rank`가 근거와 함께 고른다. 주제 없는 질문은 임베딩·재정렬을 부르지 않는다. 주제어 임베딩은 최근 500개를 기억한다 — GMS 임베딩 한 번이 2.2~2.5초다.
- 마감은 판정 시작(슬롯 호출 뒤)부터 `getit.search.theme.deadline`(기본 9초). 임베딩·재정렬 실패는 `unresolvedValues`의 `UNAVAILABLE`로 주제를 빼고 찾고, 맞는 공연 없음은 `NOT_FOUND`로 결과를 비운다. 어느 쪽도 원문 검색어 대체 경로로 가지 않는다.
- 벡터 저장소는 없다. `performance.synopsis_embedding`을 메모리에 올려(5분 TTL) 전수 비교한다.
- **줄거리는 마이그레이션으로만 들어온다**(`V71__load_performance_synopsis.sql`, `PERF-SYNOP-002`). 소개 이미지를 전사해 원문 그대로 잘라낸 것이고 모델이 쓴 문장은 없다. 임베딩은 `SynopsisEmbeddingJob`이 10분마다 가상 스레드에서 채운다(`PERF-SYNOP-003`).
- 테스트 `SearchThemeApiTest`는 트랜잭션으로 감싸지 않는다. 주제 해석이 다른 스레드의 다른 연결로 DB를 읽어 커밋 전 데이터를 못 보기 때문이다.
