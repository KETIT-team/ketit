/**
 * 공연명 끝에서 **공연장 이름을 되풀이하는 괄호만** 뗀다.
 *
 * KOPIS `prfnm`에는 `한뼘사이 [라온아트홀]`처럼 공연장이 제목에 들어 있는 건이 있다. 공연장을
 * 바로 아래 줄에 함께 그리는 화면에서는 같은 말이 두 번 보인다(S15P21B105-150).
 *
 * **적재 시점에 떼지 않는 이유가 있다.** 검색 술어는 `p.title LIKE` 또는 `l.description LIKE`만
 * 보고 `venue_name`은 보지 않는다(`SearchRepository`·`SearchChatRepository`, `SRCH-FLT-001`).
 * 저장값에서 대괄호를 떼면 `라온아트홀`로 검색했을 때 그 공연이 더는 걸리지 않는다. 즉 제목
 * 자체가 틀린 값이 아니라, 제목과 공연장을 나란히 그리는 **자리**에서만 군더더기인 것이다.
 * 그래서 공연장 중복 괄호(`KopisHttpClient.venueName`)와 달리 이건 화면에서 푼다.
 *
 * 떼는 조건은 공연장 중복 괄호와 같은 판단이다 — **대괄호 안이 공연장 이름과 같을 때만** 뗀다.
 * `[앵콜]`·`[서울]`처럼 다른 것이 적힌 대괄호는 정보라서 그대로 둔다.
 *
 * **소괄호는 떼지 않는다.** KOPIS 제목의 소괄호는 `(서울)`·`(2차)`처럼 공연 자체를 가리키는
 * 말이 들어가는 자리이고, 공연장을 적는 관행은 대괄호 쪽이다. 같은 이름일 때만 떼니 소괄호를
 * 넣어도 안전하긴 하지만, 좁게 두는 편이 낫다고 판단했다(2026-09-18).
 */
const TRAILING_BRACKET = /\s*\[([^[\]]+)\]\s*$/

/** 공백 차이만으로 다르다고 보지 않는다 — KOPIS는 같은 이름에 군더더기 공백을 섞어 준다. */
function normalize(value: string) {
  return value.replace(/\s+/g, ' ').trim()
}

export default function titleWithoutVenue(title: string, venueName: string | null | undefined) {
  if (!venueName) return title

  const match = TRAILING_BRACKET.exec(title)
  if (!match) return title

  const inside = normalize(match[1])
  const venue = normalize(venueName)
  // 백필 전 행은 공연장이 아직 `라온아트홀 (라온아트홀)`이다. 시설명 부분과도 견준다.
  const facility = normalize(venue.replace(/\s*\([^()]*\)\s*$/, ''))
  if (inside !== venue && inside !== facility) return title

  const stripped = title.slice(0, match.index).trim()
  // 제목이 공연장 이름뿐이면 뗄 것이 아니다 — 빈 제목을 그리는 것보다 중복이 낫다.
  return stripped === '' ? title : stripped
}
