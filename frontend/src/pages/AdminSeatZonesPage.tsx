import { useState } from 'react'
import { ApiError, apiRequest, catalogApi, type PerformanceListItem } from '../api'
import { useAuth } from '../auth/AuthProvider'
import Button from '../features/common/Button'
import { ErrorState } from '../features/common/AsyncState'
import SearchField from '../features/market/SearchField'
import PosterImage from '../features/common/PosterImage'
import { withoutUnit } from '../features/common/withoutUnit'

const parseZones = (value: string) => value.split('\n').map((item) => item.trim()).filter(Boolean)

/**
 * `구역`을 붙여 적은 줄을 뗀 값으로 바꾼다. 여기 적은 값이 판매 등록의 선택 목록이 되고
 * 판매자는 그 값을 그대로 고르므로, `A구역`으로 두면 자동구매에 `A`로 건 구매자가 그 매물을
 * 못 잡는다(`AP-MATCH-005` 정확히 일치). 화면은 `zoneLabel`이 단위를 붙여 보인다.
 * 판매 등록·자동구매와 같이 권하기만 하고 저절로 떼지 않는다 — `가구역`처럼 단위까지가 이름인
 * 공연장도 있다.
 */
const stripUnits = (value: string) => value.split('\n').map((line) => withoutUnit(line, '구역') ?? line).join('\n')
const unitLines = (value: string) => parseZones(value).filter((zone) => withoutUnit(zone, '구역') !== null)

/** 공연을 고를 때 이름만으로는 같은 제목의 다른 시즌·공연장을 가르기 어렵다. 포스터와 기간을 같이 보인다. */
function PerformanceIdentity({ item }: { item: PerformanceListItem }) {
  return <div className="flex min-w-0 items-start gap-3">
    <PosterImage src={item.posterUrl} alt={`${item.title} 포스터`} width={96} height={128} className="aspect-[3/4] w-14 shrink-0 rounded-sm bg-soft object-cover" />
    <div className="min-w-0"><b className="block break-keep text-ink">{item.title}</b><span className="mt-1 block text-sm text-ink-secondary">{item.venueName ?? '공연장 정보 없음'}</span><span className="block text-sm text-ink-secondary tabular-nums">{item.startsOn} ~ {item.endsOn}</span></div>
  </div>
}

export default function AdminSeatZonesPage() {
  const { token } = useAuth()
  const [query, setQuery] = useState('')
  const [items, setItems] = useState<PerformanceListItem[]>([])
  const [selected, setSelected] = useState<PerformanceListItem | null>(null)
  const [zones, setZones] = useState('')
  const [loading, setLoading] = useState(false)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [notice, setNotice] = useState('')

  async function search() {
    const term = query.trim()
    if (!term) return
    setLoading(true); setError(null); setNotice('')
    try { setItems((await catalogApi.performances({ q: term, limit: 20 })).items) }
    catch (cause) { setError(cause) }
    finally { setLoading(false) }
  }
  async function select(performance: PerformanceListItem) {
    setSelected(performance); setLoading(true); setError(null); setNotice('')
    try {
      const response = await apiRequest<{ performanceId: number; zones: string[] }>(`/api/admin/performances/${performance.id}/seat-zones`, { token: token ?? '' })
      setZones(response.zones.join('\n'))
    } catch (cause) { setError(cause) }
    finally { setLoading(false) }
  }
  async function save() {
    if (!selected) return
    setSaving(true); setError(null); setNotice('')
    try {
      const response = await apiRequest<{ performanceId: number; zones: string[] }>(`/api/admin/performances/${selected.id}/seat-zones`, {
        method: 'PUT', token: token ?? '', body: { zones: parseZones(zones) },
      })
      setZones(response.zones.join('\n')); setNotice(response.zones.length ? '공식 구역 목록을 저장했습니다.' : '공식 구역 목록을 비웠습니다. 판매자는 직접 입력할 수 있습니다.')
    } catch (cause) { setError(cause) }
    finally { setSaving(false) }
  }

  return <div className="grid gap-5">
    <h1 className="sr-only">공연 구역 관리</h1>
    <p className="text-sm leading-6 text-ink-secondary">공연별 공식 구역을 등록하면 판매등록에서 선택 목록으로 표시됩니다.</p>
    {/* 검색창은 입력을 250ms 뒤에야 `onChange`로 넘긴다. 치자마자 `검색`을 누르면 빈 검색어라 아무 일도
        없었다 — 초안을 바로 받는다(`onDraftChange`). */}
    <form className="flex gap-2" onSubmit={(event) => { event.preventDefault(); void search() }}><SearchField value={query} onChange={setQuery} onDraftChange={setQuery} placeholder="공연명 검색" label="관리할 공연 검색" maxLength={100} /><Button type="submit" busy={loading}>검색</Button></form>
    {error !== null && <ErrorState error={error instanceof ApiError ? error : new ApiError(0, 'UNKNOWN_ERROR', '요청을 처리하지 못했습니다.')} action={<Button variant="secondary" onClick={() => selected ? void select(selected) : void search()}>다시 시도</Button>} />}
    {!selected && items.length > 0 && <ul className="grid gap-2" aria-label="공연 검색 결과">{items.map((item) => <li key={item.id}><button type="button" className="w-full rounded-md border border-line bg-surface p-3 text-left" onClick={() => void select(item)}><PerformanceIdentity item={item} /></button></li>)}</ul>}
    {selected && <section className="grid gap-4 rounded-md border border-line bg-surface p-4"><div className="flex items-start justify-between gap-3"><h2 className="sr-only">{selected.title}</h2><PerformanceIdentity item={selected} /><button type="button" className="shrink-0 text-sm font-bold text-brand-green" onClick={() => { setSelected(null); setZones(''); setNotice('') }}>변경</button></div><label className="grid gap-2 text-sm font-bold text-ink">구역 목록<textarea value={zones} onChange={(event) => setZones(event.target.value)} rows={8} maxLength={3099} placeholder={'A\nB\n플로어'} className="w-full rounded-md border border-line p-3 text-base font-normal" /><span className="text-xs font-normal leading-5 text-ink-secondary">구역 이름만 한 줄에 하나씩 적어 주세요(A구역 → A). 층은 판매자가 따로 적으니 넣지 않습니다. 비우고 저장하면 이 공연은 판매자가 직접 입력합니다.</span></label>{unitLines(zones).length > 0 && <div role="status" className="flex flex-wrap items-center justify-between gap-2 rounded-md bg-soft p-3 text-sm text-ink"><span>‘{unitLines(zones)[0]}’처럼 ‘구역’을 붙인 줄이 {unitLines(zones).length}개 있어요. 화면에는 ‘구역’이 자동으로 붙어요.</span><button type="button" className="min-h-11 shrink-0 font-bold text-brand-green" onClick={() => setZones(stripUnits(zones))}>‘구역’ 떼기</button></div>}<Button onClick={() => void save()} busy={saving}>{saving ? '저장 중…' : '구역 목록 저장'}</Button>{notice && <p role="status" className="rounded-md bg-green-soft p-3 text-sm font-bold text-brand-green">{notice}</p>}</section>}
  </div>
}
