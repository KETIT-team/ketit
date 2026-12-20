import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router'
import { catalogApi } from '../api/catalog'
import type { PerformanceSummary } from '../api/types'
import { ApiError, createIdempotencyKey } from '../api/client'
import { tradeApi, type AutomaticPurchase } from '../api/commerce'
import { useAuth } from '../auth/AuthProvider'
import Button from '../features/common/Button'
import { buttonClass } from '../features/common/buttonStyles'
import { ErrorState, LoadingState } from '../features/common/AsyncState'
import Modal from '../features/common/Modal'
import { cardClass, TabBar } from '../features/my/ui'
import AgentRunningCard from '../features/agents/AgentRunningCard'
import AgentEndedCard from '../features/agents/AgentEndedCard'
import { PlusIcon } from '../AppShell/icons'
import { recordAt, sessionAt } from '../features/common/datetime'
import { afterRegistration } from '../features/agents/agentRegistered'
import { extensionBlockedMessages, planExtension, planRecreate, recreateBlockedMessages } from '../features/agents/agentExtension'
import { ONE_PER_PERFORMANCE_CODE, ONE_PER_PERFORMANCE_MESSAGE } from '../features/agents/agentLimit'

const RUNNING = new Set<AutomaticPurchase['status']>(['ACTIVE', 'PAYMENT_PENDING'])
/** 한 공연의 회차를 끝까지 받을 때의 페이지 상한(100건씩). 서버가 커서를 계속 돌려줘도 여기서 멈춘다. */
const MAX_SESSION_PAGES = 10

/**
 * 조건에 건 회차의 시작 시각. 자동구매 응답은 `sessionId`만 싣는다.
 * **지난 회차까지, 커서 끝까지** 받는다 — 앞으로의 첫 페이지만 보면 끝난 자동구매와 회차가
 * 100개를 넘는 공연에서 일시를 못 찾아 카드가 비었다. 회차를 건 자동구매가 있는 공연만 부른다.
 */
/** 목록 한 페이지 크기(서버 상한)와 받을 페이지 수 상한. 진행 중은 공연당 하나라(`AP-REG-010`) 대개 한 번에 끝난다. */
const AGENT_PAGE_LIMIT = 100
const MAX_AGENT_PAGES = 10

/**
 * 내 자동구매를 커서가 마를 때까지 받는다. 서버는 최신 등록순 페이지로 주므로(trade-api.md) 첫 페이지만 보면
 * 오래전에 걸어 둔 진행 중 자동구매가 탭에서 빠져 취소·연장할 길이 없고, 탭 개수와 재등록 1회 판정도 틀린다.
 * 상한에 닿으면 `hasNext`를 참으로 돌려 `기록 비우기`가 `모두`라고 묻게 한다.
 */
async function allAgents(token: string): Promise<{ items: AutomaticPurchase[]; hasNext: boolean }> {
  const items: AutomaticPurchase[] = []
  let cursor: string | undefined
  for (let page = 0; page < MAX_AGENT_PAGES; page += 1) {
    const result = await tradeApi.automaticPurchases(token, cursor, { limit: AGENT_PAGE_LIMIT })
    items.push(...result.items)
    if (!result.hasNext || !result.nextCursor) return { items, hasNext: false }
    cursor = result.nextCursor
  }
  return { items, hasNext: true }
}

async function sessionStarts(performanceId: number): Promise<Record<number, string>> {
  const starts: Record<number, string> = {}
  let cursor: string | undefined
  for (let page = 0; page < MAX_SESSION_PAGES; page += 1) {
    const result = await catalogApi.sessions(performanceId, cursor, { upcomingOnly: false })
    for (const session of result.items) starts[session.id] = session.startsAt
    if (!result.nextCursor) break
    cursor = result.nextCursor
  }
  return starts
}

/**
 * 서버가 거절한 이유를 사용자의 다음 행동으로 옮긴다.
 *
 * <p>특히 재등록의 409 PAYMENT_METHOD_INVALID가 중요하다 — 카드가 해지·미확정이면 이 버튼은
 * 몇 번을 눌러도 실패한다(trade-api.md §recreate). 이유를 말해 주지 않으면 막다른 길이 된다.
 */
const errorMessages: Record<string, string> = {
  PAYMENT_METHOD_INVALID: '연결된 카드를 쓸 수 없습니다. 결제수단을 등록하거나 교체한 뒤 다시 시도해주세요.',
  AGENT_NOT_RECREATABLE: '아직 끝나지 않은 자동구매예요. 결과가 나온 뒤에 다시 등록할 수 있습니다.',
  AGENT_ALREADY_RECREATED: '이미 같은 조건으로 다시 등록했어요. 새 조건으로 등록해주세요.',
  // 같은 공연에 진행 중인 다른 자동구매가 있다(`AP-REG-010`). 원본이 끝났어도 재등록은 이 제한을 받는다.
  [ONE_PER_PERFORMANCE_CODE]: ONE_PER_PERFORMANCE_MESSAGE,
  // 버튼은 이전 기록에만 있어 평소엔 닿지 않는다. 낡은 목록에서 눌렀을 때의 안전망이다(AP-REG-011).
  AGENT_NOT_HIDEABLE: '진행 중인 자동구매는 지울 수 없어요. 먼저 취소해 주세요.',
  VERSION_CONFLICT: '다른 곳에서 먼저 변경됐습니다. 최신 목록을 다시 불러왔어요.',
  IDEMPOTENCY_KEY_REUSED: '요청 내용이 변경되었습니다. 다시 시도해주세요.',
  IDEMPOTENCY_REQUEST_IN_PROGRESS: '이전 요청을 처리하고 있습니다. 잠시 후 다시 시도해주세요.',
}

export default function ApiAgentListPage({ showCreateAction = false }: { showCreateAction?: boolean }) {
  const { token } = useAuth()
  const location = useLocation()
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const tab = params.get('sub') === 'ended' ? 'ended' : 'running'
  const setTab = (next: string) => setParams((prev) => {
    const merged = new URLSearchParams(prev)
    if (next === 'running') merged.delete('sub'); else merged.set('sub', next)
    return merged
  }, { replace: true })

  const [items, setItems] = useState<AutomaticPurchase[]>([])
  const [titles, setTitles] = useState<Record<number, string>>({})
  const [posters, setPosters] = useState<Record<number, string | null>>({})
  const [venues, setVenues] = useState<Record<number, string>>({})
  const [performancesById, setPerformancesById] = useState<Record<number, PerformanceSummary>>({})
  const [starts, setStarts] = useState<Record<string, string>>({})
  /** 공연별 마지막 회차 시작 시각 — 연장 상한(AP-REG-003). 회차를 받아 온 공연만 안다. */
  const [finals, setFinals] = useState<Record<number, string>>({})
  const [loading, setLoading] = useState(true)
  // 목록을 한 번이라도 받았는지. 연장·취소·재등록 뒤의 재조회는 보이던 카드를 둔 채 돌린다 —
  // 목록 전체를 LoadingState로 바꾸면 스크롤이 맨 위로 튄다. 실패해도 목록은 두고 오류만 위에 뜬다.
  const [loaded, setLoaded] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const errorBanner = useRef<HTMLDivElement>(null)
  const revealActionError = useRef(false)
  const [busyId, setBusyId] = useState<number | null>(null)
  const [notice, setNotice] = useState((location.state as { notice?: string } | null)?.notice ?? '')
  const [cancelTarget, setCancelTarget] = useState<AutomaticPurchase | null>(null)
  /** 목록에서 지울 이전 기록 한 건, 또는 `기록 비우기` 확인 중인지(`AP-REG-011`). 되돌리는 API가 없어 둘 다 확인을 받는다. */
  const [hideTarget, setHideTarget] = useState<AutomaticPurchase | null>(null)
  const [clearOpen, setClearOpen] = useState(false)
  const [clearing, setClearing] = useState(false)
  /** 첫 페이지 뒤에 더 있는가. 그러면 `기록 비우기`가 지울 개수를 화면이 모른다 — 서버는 전부 지운다. */
  const [hasMore, setHasMore] = useState(false)

  // 1분에 한 번만 올린다. 카드마다 타이머를 두지 않는다(설계 §3.4).
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 60_000)
    return () => window.clearInterval(timer)
  }, [])

  const load = useCallback(async () => {
    if (!token) return
    setLoading(true); setError(null)
    try {
      const page = await allAgents(token)
      const ids = [...new Set(page.items.map((item) => item.performanceId))]
      const performances = await Promise.all(ids.map((id) => catalogApi.performance(id)))
      // 회차를 걸지 않은 자동구매도 공연 마지막 회차를 안다 — 연장·재등록의 만료 상한이다(AP-REG-003).
      const sessionMaps = await Promise.all(ids.map((id) => sessionStarts(id)))
      const nextStarts: Record<string, string> = {}
      const nextFinals: Record<number, string> = {}
      sessionMaps.forEach((map, index) => {
        for (const [sessionId, startsAt] of Object.entries(map)) {
          nextStarts[`${ids[index]}:${sessionId}`] = startsAt
          const final = nextFinals[ids[index]]
          if (!final || Date.parse(startsAt) > Date.parse(final)) nextFinals[ids[index]] = startsAt
        }
      })
      setItems(page.items)
      setHasMore(page.hasNext)
      setTitles(Object.fromEntries(performances.map((item) => [item.id, item.title])))
      setPosters(Object.fromEntries(performances.map((item) => [item.id, item.posterUrl])))
      setVenues(Object.fromEntries(performances.map((item) => [item.id, item.venueName])))
      setPerformancesById(Object.fromEntries(performances.map((item) => [item.id, item])))
      setStarts(nextStarts)
      setFinals(nextFinals)
      setLoaded(true)
    } catch (cause) { setError(cause) } finally { setLoading(false) }
  }, [token])
  // eslint-disable-next-line react/set-state-in-effect
  useEffect(() => { void load() }, [load])
  useEffect(() => {
    if (error === null || !revealActionError.current) return
    revealActionError.current = false
    errorBanner.current?.scrollIntoView?.({ block: 'nearest' })
  }, [error])

  const startsOf = (item: AutomaticPurchase) => item.sessionId === null ? null : starts[`${item.performanceId}:${item.sessionId}`] ?? null
  /** 카드 머리의 `일시 · 공연장`. 회차를 걸지 않았으면 `전체 회차`, 일시를 못 찾으면 `지정 회차`다. */
  const eventInfoOf = (item: AutomaticPurchase) => {
    const startsAt = startsOf(item)
    const when = item.sessionId === null ? '전체 회차' : startsAt ? sessionAt(startsAt) : '지정 회차'
    return venues[item.performanceId] ? `${when} · ${venues[item.performanceId]}` : when
  }

  /** 재등록 버튼 대신 적을 이유. 카드는 목록 타이머의 `now`로 그리고, 누를 때는 `mutate`가 다시 잰다. */
  const recreateBlockedOf = (item: AutomaticPurchase) => {
    const plan = planRecreate(now, finals[item.performanceId], startsOf(item))
    return plan.ok ? null : recreateBlockedMessages[plan.reason]
  }

  /** 재등록은 성공하거나 확정 거절될 때까지 본문과 멱등키를 함께 붙들고 있는다. */
  const recreateAttempt = useRef<{ id: number; body: { expiresAt: string }; key: string } | null>(null)

  async function mutate(id: number, action: 'cancel' | 'extend' | 'recreate') {
    if (!token) return
    const item = items.find((candidate) => candidate.id === id)
    if (!item) return
    // 연장은 누른 시각으로 다시 잰다 — 카드가 쓰는 `now`는 1분마다만 오른다.
    // eslint-disable-next-line react/purity
    const extension = action === 'extend' ? planExtension(item.expiresAt, Date.now(), finals[item.performanceId]) : null
    if (extension && !extension.ok) { setError(null); setNotice(extensionBlockedMessages[extension.reason]); return }
    // 재등록 만료도 누른 시각으로 잰다. 카드가 버튼을 감췄더라도 목록이 1분마다만 갱신되니 여기서 한 번 더 본다.
    // eslint-disable-next-line react/purity
    const recreatePlan = action === 'recreate' ? planRecreate(Date.now(), finals[item.performanceId], startsOf(item)) : null
    if (recreatePlan && !recreatePlan.ok) { setError(null); setNotice(recreateBlockedMessages[recreatePlan.reason]); return }
    setBusyId(id); setError(null)
    try {
      if (action === 'cancel') await tradeApi.cancelAutomaticPurchase(token, id, item.version)
      if (extension?.ok) await tradeApi.extendAutomaticPurchase(token, id, { version: item.version, expiresAt: extension.expiresAt.toISOString() })
      if (recreatePlan?.ok) {
        // 만료 시각이 클릭 시각 기준이라 재시도마다 본문이 달라진다. 본문과 키를 함께 붙들어
        // 두지 않으면 결과를 모르는 재시도가 자동구매를 두 건 만든다(서버는 본문 해시도 본다).
        const held = recreateAttempt.current
        const attempt = held?.id === id ? held : { id, body: { expiresAt: recreatePlan.expiresAt.toISOString() }, key: createIdempotencyKey() }
        recreateAttempt.current = attempt
        const recreated = await tradeApi.recreateAutomaticPurchase(token, id, attempt.body, attempt.key)
        recreateAttempt.current = null
        const { to, notice } = afterRegistration(recreated, '같은 조건으로 자동구매를 다시 등록했습니다.')
        if (recreated.orderId !== null) { navigate(to, { state: { notice } }); return }
        setNotice(notice)
        // 기다리는 중이면 진행 중 탭에, 바로 실패했으면 이유가 적힌 이전 기록 탭에 있다.
        setTab(recreated.status === 'PAYMENT_FAILED' ? 'ended' : 'running')
      } else setNotice(extension?.ok ? `만료 시각을 ${recordAt(extension.expiresAt)}까지 연장했습니다.` : '자동구매를 취소했습니다.')
      await load()
    } catch (cause) {
      // 4xx는 서버가 결과를 확정한 응답이다. 그 키를 계속 들고 있으면 같은 거절만 재생된다.
      if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500
          && cause.code !== 'IDEMPOTENCY_REQUEST_IN_PROGRESS') recreateAttempt.current = null
      // 409는 우리가 들고 있는 version이 낡았다는 뜻이다(다른 탭·자동 매칭이 먼저 올렸다).
      // 새로 받아 두지 않으면 사용자가 다시 눌러도 같은 409만 반복된다. 처리 중 충돌은
      // 버전 문제가 아니라 잠시 뒤 다시 하면 되는 것이라 제외한다.
      // load()가 error를 비우므로 작업 오류를 보여 주기 전에 부른다.
      if (cause instanceof ApiError && cause.status === 409
          && cause.code !== 'IDEMPOTENCY_REQUEST_IN_PROGRESS') await load()
      revealActionError.current = true
      setError(cause)
    } finally { setBusyId(null) }
  }

  /**
   * 이전 기록 지우기. 행과 상태는 서버에 남고 목록에서만 빠진다(`AP-REG-011`) — 결제·주문 기록과
   * 재등록 1회 판정도 그대로다. 409(`AGENT_NOT_HIDEABLE`)면 들고 있던 목록이 낡은 것이라 새로 받는다.
   */
  async function hide(target: { one: AutomaticPurchase } | { all: true }) {
    if (!token) return
    if ('one' in target) setBusyId(target.one.id); else setClearing(true)
    setError(null)
    try {
      if ('one' in target) {
        await tradeApi.hideAutomaticPurchase(token, target.one.id)
        setNotice('이전 기록을 지웠어요.')
      } else {
        const { hiddenCount } = await tradeApi.hideEndedAutomaticPurchases(token)
        setNotice(`끝난 자동구매 ${hiddenCount}개를 목록에서 지웠어요.`)
      }
      await load()
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 409) await load()
      revealActionError.current = true
      setError(cause)
    } finally { setBusyId(null); setClearing(false) }
  }

  const running = items.filter((item) => RUNNING.has(item.status))
  const ended = items.filter((item) => !RUNNING.has(item.status))
  const shown = tab === 'running' ? running : ended
  // 등록 동선은 목록 흐름 안에 둔다 — 탭 위에 버튼 하나만 뜬 줄은 탭과 목록 사이 시선을 끊었다.
  // 진행 중이 비면 빈 상태가, 있으면 목록 끝 타일이 등록으로 보낸다. 이전 기록 탭의 다음 행동은
  // 등록이 아니라서 자동구매가 하나도 없는 첫 사용자에게만 같은 안내를 준다.
  const offerCreate = items.length === 0 || (tab === 'running' && showCreateAction)
  // 이미 재생성된 원본은 목록에서 알아본다 — 다시 눌러도 409만 나는 버튼을 지운다(AP-REG-007).
  // 서버가 준 `recreated`가 정본이다 — 재등록본을 지웠거나 다음 페이지에 있으면 목록으로는 모른다.
  const recreatedSources = new Set(items.map((item) => item.sourceAgentId).filter((id): id is number => id !== null))

  return <div className="grid gap-5">
    {notice && <p role="status" className="rounded-md bg-green-soft p-3 text-sm font-semibold text-brand-green">{notice}</p>}
    {error !== null && <div ref={errorBanner}><ErrorState
      error={error instanceof ApiError && errorMessages[error.code] ? new Error(errorMessages[error.code]) : error}
      action={error instanceof ApiError && error.code === 'PAYMENT_METHOD_INVALID'
        ? <Link className={buttonClass()} to="/my/payments">결제수단 관리로 가기</Link>
        // 막고 있는 자동구매는 진행 중 탭에 있다. 재등록은 이전 기록 탭에서 누르므로 그리로 옮겨 준다.
        : error instanceof ApiError && error.code === ONE_PER_PERFORMANCE_CODE
          ? <Button onClick={() => { setError(null); setTab('running') }}>진행 중 자동구매 보기</Button>
          : <Button onClick={() => void load()}>다시 불러오기</Button>} /></div>}
    {loading && !loaded ? <LoadingState message="자동구매 목록을 불러오는 중이에요." /> : <>
      <TabBar
        active={tab}
        onSelect={setTab}
        tabs={[
          { id: 'running', label: '진행 중', count: running.length },
          { id: 'ended', label: '이전 기록', count: ended.length },
        ]}
      />
      {tab === 'ended' && ended.length > 0 && <div className="-my-2 flex justify-end">
        <button type="button" disabled={clearing} onClick={() => setClearOpen(true)}
          className="min-h-11 rounded-md px-2 text-sm font-bold text-ink-secondary hover:text-ink disabled:opacity-50">
          기록 비우기
        </button>
      </div>}
      {shown.length === 0
        ? <div className={`${cardClass} grid justify-items-center gap-2 px-6 py-10 text-center`}>
            <p className="text-base font-bold text-ink">
              {tab === 'running' ? '지금 기다리는 자동구매가 없어요' : '끝난 자동구매가 없어요'}
            </p>
            {offerCreate && <>
              <p className="text-balance text-sm text-ink-secondary">원하는 공연·좌석·가격을 걸어 두면 맞는 매물이 나오는 즉시 결제해요.</p>
              <Link className={`${buttonClass('accent')} mt-3`} to="/agents/new">자동구매 등록하기</Link>
            </>}
          </div>
        // 열을 minmax(0, 1fr)로 못박는다. 열 정의가 없으면 auto 트랙이라 카드 안 `truncate` 줄(회차 · 공연장)의
        // 글자 폭이 그대로 카드 폭이 돼 화면 밖으로 늘어났다 — 말줄임이 걸리지 않았다(S15P21B105-392).
        : <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
            {shown.map((item) => {
              const title = titles[item.performanceId] ?? `공연 #${item.performanceId}`
              if (RUNNING.has(item.status)) {
                return <AgentRunningCard key={item.id} agent={item} title={title}
                  eventInfo={eventInfoOf(item)} performance={performancesById[item.performanceId]} sessionStartsAt={startsOf(item)} finalSessionStartsAt={finals[item.performanceId] ?? null}
                  posterUrl={posters[item.performanceId] ?? null} now={now} busy={busyId === item.id}
                  onExtend={() => void mutate(item.id, 'extend')} onCancel={() => setCancelTarget(item)} />
              }
              return <AgentEndedCard key={item.id} agent={item} title={title} busy={busyId === item.id}
                eventInfo={eventInfoOf(item)}
                recreated={item.recreated === true || recreatedSources.has(item.id)} onRecreate={() => void mutate(item.id, 'recreate')}
                recreateBlocked={recreateBlockedOf(item)}
                onHide={() => setHideTarget(item)} />
            })}
            {tab === 'running' && showCreateAction && <Link to="/agents/new"
              className="flex min-h-14 items-center justify-center gap-2 rounded-md border-2 border-dashed border-line px-4 py-3 text-sm font-bold text-ink-secondary transition-colors hover:border-green-deep hover:bg-green-soft hover:text-green-deep">
              <PlusIcon />새 자동구매 등록
            </Link>}
          </div>}
    </>}
    <Modal
      open={cancelTarget !== null}
      onClose={() => setCancelTarget(null)}
      title={cancelTarget ? `${titles[cancelTarget.performanceId] ?? `공연 #${cancelTarget.performanceId}`} 자동구매를 취소할까요?` : '자동구매를 취소할까요?'}
      placement="bottom"
    >
      <p className="text-sm text-ink-secondary">취소하면 이 조건으로 더 이상 매물을 찾지 않아요. 같은 조건으로 다시 등록할 수 있어요.</p>
      <div className="mt-5 flex gap-2">
        <Button variant="secondary" onClick={() => setCancelTarget(null)}>그대로 두기</Button>
        <Button variant="danger" onClick={() => { const target = cancelTarget; setCancelTarget(null); if (target) void mutate(target.id, 'cancel') }}>
          취소할게요
        </Button>
      </div>
    </Modal>
    <Modal
      open={hideTarget !== null}
      onClose={() => setHideTarget(null)}
      title="이 기록을 지울까요?"
      placement="bottom"
    >
      <p className="text-sm text-ink-secondary">목록에서만 지워지고 결제·주문 기록은 그대로 남아요. 지운 기록은 다시 볼 수 없어요.</p>
      <div className="mt-5 flex gap-2">
        <Button variant="secondary" onClick={() => setHideTarget(null)}>그대로 두기</Button>
        <Button variant="danger" onClick={() => { const target = hideTarget; setHideTarget(null); if (target) void hide({ one: target }) }}>
          지울게요
        </Button>
      </div>
    </Modal>
    <Modal
      open={clearOpen}
      onClose={() => setClearOpen(false)}
      title={hasMore ? '끝난 자동구매를 모두 목록에서 지울까요?' : `끝난 자동구매 ${ended.length}개를 목록에서 지울까요?`}
      placement="bottom"
    >
      <p className="text-sm text-ink-secondary">결제·주문 기록은 그대로 남아요. 진행 중인 자동구매는 지우지 않아요.</p>
      <div className="mt-5 flex gap-2">
        <Button variant="secondary" onClick={() => setClearOpen(false)}>그대로 두기</Button>
        <Button variant="danger" onClick={() => { setClearOpen(false); void hide({ all: true }) }}>
          비울게요
        </Button>
      </div>
    </Modal>
  </div>
}
