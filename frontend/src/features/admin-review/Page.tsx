import { useEffect, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ApiError } from '../../api'
import { useAuth } from '../../auth/AuthProvider'
import { AdminGate } from '../admin-disputes/Pages'
import { AdminError, panel } from '../admin-disputes/shared'
import { LoadingState } from '../common/AsyncState'
import Button from '../common/Button'
import Modal from '../common/Modal'
import { recordAt } from '../common/datetime'
import { limitText } from '../common/textLength'
import { EmptyNote } from '../my/ui'
import { adminReviewApi, type AdminReviewApi, type ReviewKind } from './api'
import { kinds, reviewCards, type ReviewAction, type ReviewCard } from './reviewCard'

const NOTE_MAX = 500

export default function AdminReviewsRoute() {
  const { token } = useAuth()
  return <AdminGate><AdminReviewsView api={adminReviewApi} token={token ?? ''} /></AdminGate>
}

export function AdminReviewsView({ api, token }: { api: AdminReviewApi; token: string }) {
  const [params] = useSearchParams()
  const selected = kinds.find(({ kind }) => kind === (params.get('kind') ?? 'payments'))
  if (!selected) return <AdminError error={new ApiError(422, 'VALIDATION_FAILED', '허용되지 않은 종류입니다.')} />
  const cursor = params.get('cursor') ?? undefined
  return <div className="grid w-full gap-4 pb-[max(2rem,env(safe-area-inset-bottom))]">
    <h1 className="sr-only">대금 확인</h1>
    <nav aria-label="확인할 종류" className="grid grid-cols-4 border-b border-line">
      {kinds.map(({ kind, label }) => <Link key={kind} to={`/admin/reviews?kind=${kind}`} aria-current={kind === selected.kind ? 'page' : undefined}
        className={`flex min-h-11 items-center justify-center border-b-2 px-2 text-sm font-bold ${kind === selected.kind ? 'border-brand-green text-brand-green' : 'border-transparent text-ink-secondary'}`}>{label}</Link>)}
    </nav>
    <p className="break-keep text-sm text-ink-secondary">{selected.guide} 오래 기다린 건부터 표시합니다.</p>
    <Queue key={`${token}-${selected.kind}-${cursor ?? ''}`} api={api} token={token} kind={selected.kind} cursor={cursor} />
  </div>
}

type Choice = { card: ReviewCard; action: ReviewAction }

function Queue({ api, token, kind, cursor }: { api: AdminReviewApi; token: string; kind: ReviewKind; cursor?: string }) {
  const [, setParams] = useSearchParams()
  const [page, setPage] = useState<{ cards: ReviewCard[]; nextCursor: string | null } | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [revision, revise] = useState(0)
  // 닫히는 전환 동안에도 내용이 남아야 하므로 고른 것과 열림을 따로 둔다.
  const [choice, setChoice] = useState<Choice | null>(null)
  const [open, setOpen] = useState(false)
  const [note, setNote] = useState('')
  const [notice, setNotice] = useState('')
  const [failure, setFailure] = useState<unknown>(null)
  const [pending, setPending] = useState(false)
  const lock = useRef(false)
  const live = useRef(true)
  useEffect(() => { live.current = true; return () => { live.current = false } }, [])
  useEffect(() => {
    let active = true
    api.list(token, kind, cursor)
      .then(p => { if (active) setPage({ cards: reviewCards(kind, p.items), nextCursor: p.hasNext ? p.nextCursor : null }) })
      .catch(e => { if (active) setError(e) })
    return () => { active = false }
  }, [api, token, kind, cursor, revision])
  const refresh = () => { setPage(null); setError(null); revise(n => n + 1) }
  const choose = (card: ReviewCard, action: ReviewAction) => { setNotice(''); setFailure(null); setNote(''); setChoice({ card, action }); setOpen(true) }

  async function decide() {
    const text = note.trim()
    if (lock.current || !choice || !text) return
    lock.current = true; setPending(true)
    try {
      await api.act(token, kind, choice.card.id, choice.action.command, text)
      if (!live.current) return
      setNotice(`${choice.card.title} 건을 처리했습니다. 목록을 다시 조회합니다.`)
    } catch (e) {
      if (!live.current) return
      setNotice(e instanceof ApiError && e.status === 409
        ? '그 사이 상태가 바뀌었습니다. 다시 조회한 내용을 확인해 주세요.'
        : '처리 결과를 확인하지 못했습니다. 자동으로 다시 보내지 않았습니다. 목록에 남아 있는지 확인해 주세요.')
      setFailure(e)
    } finally {
      lock.current = false
      if (live.current) { setPending(false); setOpen(false); refresh() }
    }
  }

  return <>
    <div><Button variant="secondary" disabled={pending} onClick={refresh}>목록 새로고침</Button></div>
    {notice && <p role="status" className="rounded-md bg-orange-soft p-4 text-sm">{notice}</p>}
    {!!failure && <AdminError error={failure} />}
    {error ? <AdminError error={error} retry={refresh} /> : !page ? <LoadingState /> : page.cards.length === 0 ? <EmptyNote>확인할 건이 없습니다.</EmptyNote> : <ul className="grid gap-3">
      {page.cards.map(card => <li key={card.id} className={panel}>
        <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1"><h2 className="min-w-0 break-keep font-bold">{card.title}</h2><strong className="tabular-nums">{card.amount.toLocaleString('ko-KR')}원</strong></div>
        <p className="mt-2 break-keep text-sm">{card.situation}</p>
        {card.warning && <p className="mt-2 break-keep rounded-md bg-orange-soft p-3 text-sm font-semibold">{card.warning}</p>}
        <p className="mt-2 break-all text-sm">{card.people}</p>
        {card.since && <p className="text-xs text-ink-secondary">{recordAt(card.since)}부터 대기</p>}
        <p className="mt-1 text-xs text-ink-secondary tabular-nums">{card.numbers}</p>
        <div className="mt-4 flex flex-wrap gap-2">{card.actions.map(action => <Button key={action.label} variant="secondary" disabled={pending} aria-label={`${card.title} ${action.label}`} onClick={() => choose(card, action)}>{action.label}</Button>)}</div>
      </li>)}
    </ul>}
    <div className="flex flex-wrap gap-3">{cursor && <Button variant="secondary" onClick={() => setParams({ kind })}>첫 페이지</Button>}{page?.nextCursor && <Button onClick={() => setParams({ kind, cursor: page.nextCursor! })}>다음 페이지</Button>}</div>
    <Modal open={open} onClose={() => { if (!lock.current) setOpen(false) }} title={choice?.action.label ?? '확인'}>
      {choice && <>
        <p className="break-keep font-bold">{choice.card.title} · {choice.card.amount.toLocaleString('ko-KR')}원</p>
        <p className="text-xs text-ink-secondary">{choice.card.numbers}</p>
        <p className="my-3 break-keep">{choice.action.consequence} 되돌릴 수 없습니다.</p>
        {choice.action.danger && <p className="mb-3 break-keep rounded-md bg-orange-soft p-3 text-sm font-semibold">{choice.action.danger}</p>}
        <label className="grid gap-2 text-sm">확인한 근거<textarea value={note} maxLength={NOTE_MAX} disabled={pending} onChange={e => setNote(limitText(e.target.value, NOTE_MAX))} className="min-h-24 w-full rounded-md border border-line p-3" /></label>
        <p className="my-2 text-xs text-ink-secondary">무엇을 보고 정했는지 적어 주세요. 서버 기록에만 남고 거래 당사자에게는 보이지 않습니다.</p>
        <Button busy={pending} disabled={!note.trim()} onClick={() => void decide()}>{pending ? '처리 중' : '확정'}</Button>
      </>}
    </Modal>
  </>
}
