import { describe, expect, it } from 'vitest'
// 원본을 그대로 읽는다. tsconfig가 node 타입을 빼 두어(`types: ["vite/client"]`)
// `node:fs`는 쓸 수 없고, 그래야 프론트 코드가 노드 API로 새지 않는다.
import appSource from '../App.tsx?raw'
import myHomeSource from '../pages/my/MyHomePage.tsx?raw'
import { chromeFor, parentFor } from './AppShell'
import { tabs } from './mobileTabs'

/**
 * 크롬 표 누락은 조용히 지나간다 — 오류도 경고도 없이 뒤로 버튼만 사라진다.
 * 실제로 `/lastcall`이 그렇게 갇혔고, 로그인·회원가입도 같은 종류였다.
 * 라우트를 추가하면서 표에 줄을 빼먹는 일을 여기서 잡는다.
 */

/** `AppShell` 바깥에서 자기 레이아웃을 그리는 화면. `BackButton`을 직접 단다. */
const OUTSIDE_APPSHELL = ['/login', '/signup', '/password-reset']

/**
 * 경로 파라미터를 실제 값처럼 바꿔 `matchPath`에 넣는다. 캐치올(`*`)은 그 자체가
 * 경로명이 아니므로 어디에도 없는 주소로 바꾼다.
 */
function probe(path: string) {
  if (path === '*') return '/no-such-route'
  return path.replace(/:[A-Za-z]+/g, '1').replace(/\/\*$/, '/x')
}

function routesInApp() {
  const found = [...appSource.matchAll(/<Route path="([^"]+)"/g)].map((match) => match[1])
  expect(found.length).toBeGreaterThan(40)
  return found
}

describe('chromeByRoute', () => {
  it('gives every routed screen a way out', () => {
    const tabRoots = new Set(tabs.map((tab) => tab.to))
    const stuck = routesInApp()
      .filter((path) => !OUTSIDE_APPSHELL.includes(path))
      .filter((path) => !tabRoots.has(path))
      .filter((path) => {
        const { backBar } = chromeFor(probe(path))
        return !backBar || backBar.back === false
      })

    expect(stuck).toEqual([])
  })

  it('only puts a back button on the automatic-purchase form among tab roots', () => {
    // 탭 루트는 목적지이지 단계가 아니다. 하나만 뒤로를 달면 하단바 안에서 동작이 갈린다
    // — `/sell`이 탭이 된 뒤 한동안 그랬다.
    // 시트(`/sell`)는 백바를 그리지 않는다. `backBar.title`은 시트 제목으로만 쓰인다.
    const withBack = tabs
      .map((tab) => tab.to)
      .filter((to) => !chromeFor(to).sheet && chromeFor(to).backBar?.back !== false && chromeFor(to).backBar !== undefined)

    expect(withBack).toEqual(['/agents'])
  })

  it('does not point a drill-down menu row at a tab root', () => {
    // `MenuItem`은 우측에 `›`를 그린다 — "들어갔다 나올 수 있다"는 약속이다.
    // 탭 루트에는 뒤로가 없어 그 약속을 못 지킨다. 맥락형 CTA(버튼·카드)는 어포던스가
    // 달라 이 규칙 밖이며, 여기서는 마이페이지 메뉴만 본다.
    const tabRoots = new Set(tabs.map((tab) => tab.to))
    const rows = [...myHomeSource.matchAll(/\['[^']+', '([^']+)'\]/g)].map((match) => match[1])
    // 정규식이 헛돌아 빈 배열을 받고 통과하는 것만 막는 보호선이다. 실제 불변식은
    // 아래 한 줄이므로, 메뉴 항목 수가 바뀌면 이 값도 같이 내린다.
    expect(rows.length).toBeGreaterThan(5)

    expect(rows.filter((to) => tabRoots.has(to))).toEqual([])
  })

  it('gives every back button an upper screen except the catch-all', () => {
    // 백바 뒤로는 히스토리가 아니라 상위 화면이다(S15P21B105-386). 새 라우트에 `parent`를 빼먹으면
    // 그 화면만 조용히 히스토리 뒤로로 돌아간다. 없는 주소(`*`)만 제자리가 없어 비운다.
    // 리다이렉트만 하는 옛 주소(`/my/offers` 등)는 화면이 없어 뺀다.
    const redirects = new Set([...appSource.matchAll(/<Route path="([^"]+)" element={<Navigate /g)].map((match) => match[1]))
    const withoutParent = routesInApp()
      .filter((path) => !OUTSIDE_APPSHELL.includes(path) && !redirects.has(path))
      .filter((path) => {
        const chrome = chromeFor(probe(path))
        return chrome.backBar && chrome.backBar.back !== false && !chrome.sheet
      })
      .filter((path) => parentFor(probe(path)) === undefined)

    expect(withoutParent).toEqual(['*'])
  })

  it.each([
    ['/my/listings', '/my'],
    ['/my/purchases', '/my'],
    ['/my/reviews/write', '/my/reviews'],
    ['/users/42/reviews', '/users/42'],
    ['/trade/7/review', '/trade/7'],
    ['/trade/7/dispute', '/trade/7'],
    ['/trade/7', '/my/purchases'],
    ['/tickets/9', '/'],
    ['/tickets/9/offers', '/tickets/9'],
    ['/checkout/9', '/tickets/9'],
    ['/chat/3', '/chat'],
    ['/agents/new', '/agents'],
    ['/disputes/5', '/my/disputes'],
    ['/admin/disputes/5', '/admin/disputes'],
    ['/admin/disputes', '/'],
    ['/admin/reviews', '/'],
    ['/lastcall', '/'],
  ])('sends the back button of %s up to %s', (path, parent) => {
    expect(parentFor(path)).toBe(parent)
  })

  it('keeps the catch-all last so it does not swallow the table', () => {
    // `matchPath('*', …)`는 모든 경로를 잡는다. `'*'` 항목이 앞으로 가면 그 뒤 항목이
    // 전부 죽어 모든 화면의 제목이 '페이지를 찾을 수 없음'이 된다.
    expect(chromeFor('/my/support').backBar?.title).toBe('고객센터')
    expect(chromeFor('/my/disputes').backBar?.title).toBe('분쟁 심사 내역')
    expect(chromeFor('/이런/주소는/없다').backBar?.title).toBe('페이지를 찾을 수 없음')
  })
})
