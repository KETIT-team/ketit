import { useState } from 'react'
import { performanceTitle } from '../market/performanceTitle'
import type { ReactNode } from 'react'
import type { PerformanceSummary } from '../../api'
import { won } from '../../data/mockData'
import Button from '../common/Button'
import PickerField from '../common/PickerField'
import { chipClass } from '../common/choiceChipStyles'
import { CheckIcon, ChevronLeftIcon } from '../../AppShell/icons'
import { fieldClass, tileClass } from './sellControlUtils'
import { limitText } from '../common/textLength'
import { dutchSchedule } from './listingForm'

/**
 * 판매 등록 위저드의 고르기 부품. 원칙은 하나다 — 타이핑은 좌석 번호와 가격만, 나머지는
 * 고른다. 회차·등급·매수·전달 방법을 자유 입력으로 받던 예전 폼은 `mm/dd/yyyy` 같은
 * 브라우저 기본 컨트롤과 "쉼표로 구분" 안내로 채워져 판매자가 화면을 읽어야 했다.
 */

const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토']
const isoDate = (year: number, month: number, day: number) => `${year}-${String(month + 1).padStart(2, '0')}-${String(day).padStart(2, '0')}`

/** 공연 기간 밖은 아예 누를 수 없는 달력. 기간 밖 회차는 어차피 검증이 막는데, 막고 나서 알려주는 것보다 못 고르게 하는 쪽이 짧다. */
export function DatePicker({ value, min, max, onPick }: { value: string; min?: string; max?: string; onPick: (date: string) => void }) {
  const today = new Date()
  const base = value || min || isoDate(today.getFullYear(), today.getMonth(), today.getDate())
  const [cursor, setCursor] = useState({ year: Number(base.slice(0, 4)), month: Number(base.slice(5, 7)) - 1 })
  const move = (delta: number) => setCursor(({ year, month }) => {
    const next = new Date(year, month + delta, 1)
    return { year: next.getFullYear(), month: next.getMonth() }
  })
  const lead = new Date(cursor.year, cursor.month, 1).getDay()
  const days = new Date(cursor.year, cursor.month + 1, 0).getDate()
  const outside = (date: string) => Boolean((min && date < min) || (max && date > max))
  return (
    <div className="grid gap-3">
      <div className="flex items-center justify-between">
        <button type="button" aria-label="이전 달" className="grid size-11 place-items-center rounded-pill active:bg-soft disabled:opacity-30"
          disabled={Boolean(min && isoDate(cursor.year, cursor.month, 1) <= min)} onClick={() => move(-1)}><ChevronLeftIcon className="size-5" /></button>
        <p className="text-base font-extrabold text-ink tabular-nums">{cursor.year}년 {cursor.month + 1}월</p>
        <button type="button" aria-label="다음 달" className="grid size-11 place-items-center rounded-pill active:bg-soft disabled:opacity-30"
          disabled={Boolean(max && isoDate(cursor.year, cursor.month, days) >= max)} onClick={() => move(1)}><ChevronLeftIcon className="size-5 rotate-180" /></button>
      </div>
      <div className="grid grid-cols-7 gap-1 text-center text-xs text-ink-secondary" aria-hidden="true">{WEEKDAYS.map((day) => <span key={day}>{day}</span>)}</div>
      <div className="grid grid-cols-7 gap-1" role="grid" aria-label="날짜">
        {Array.from({ length: lead }, (_, index) => <span key={`lead-${index}`} />)}
        {Array.from({ length: days }, (_, index) => {
          const date = isoDate(cursor.year, cursor.month, index + 1)
          const on = date === value
          return <button key={date} type="button" role="gridcell" aria-label={date} aria-selected={on} disabled={outside(date)}
            className={`grid aspect-square place-items-center rounded-md text-sm font-bold tabular-nums disabled:opacity-25 ${on ? 'bg-ink text-white' : 'text-ink active:bg-soft'}`}
            onClick={() => onPick(date)}>{index + 1}</button>
        })}
      </div>
    </div>
  )
}

/** 시·분 두 줄. 공연 시작 시각은 5분 단위를 벗어나지 않는다. */
export function TimePicker({ value, onPick, onDone }: { value: string; onPick: (time: string) => void; onDone: () => void }) {
  const hour = value.slice(0, 2)
  const minute = value.slice(3, 5)
  const cell = (on: boolean) => `grid min-h-11 place-items-center rounded-md border text-sm font-bold tabular-nums ${on ? 'border-ink bg-ink text-white' : 'border-line bg-surface text-ink active:bg-soft'}`
  return (
    <div className="grid gap-4">
      <div className="grid gap-2">
        <Label>시</Label>
        <div className="grid grid-cols-6 gap-2" role="radiogroup" aria-label="시">
          {Array.from({ length: 24 }, (_, index) => String(index).padStart(2, '0')).map((hh) => (
            <button key={hh} type="button" role="radio" aria-checked={hh === hour} className={cell(hh === hour)} onClick={() => onPick(`${hh}:${minute || '00'}`)}>{hh}</button>
          ))}
        </div>
      </div>
      <div className="grid gap-2">
        <Label>분</Label>
        <div className="grid grid-cols-6 gap-2" role="radiogroup" aria-label="분">
          {Array.from({ length: 12 }, (_, index) => String(index * 5).padStart(2, '0')).map((mm) => (
            <button key={mm} type="button" role="radio" aria-checked={mm === minute} className={cell(mm === minute)} onClick={() => onPick(`${hour || '00'}:${mm}`)}>{mm}</button>
          ))}
        </div>
      </div>
      <Button onClick={onDone}>확인</Button>
    </div>
  )
}

export function StepBar({ steps, current }: { steps: string[]; current: number }) {
  return (
    <div className="grid gap-2">
      <ol className="flex gap-1" aria-label="진행 단계">
        {steps.map((label, index) => (
          <li key={label} className={`h-1 flex-1 rounded-pill ${index <= current ? 'bg-ink' : 'bg-line'}`} aria-current={index === current ? 'step' : undefined}>
            <span className="sr-only">{label}</span>
          </li>
        ))}
      </ol>
      {/* 막대만 있으면 몇 단계 중 몇 번째인지 화면에서 읽을 수 없다 — 단계 이름은 sr-only였다. */}
      <p className="text-xs text-ink-secondary tabular-nums">{current + 1}/{steps.length} {steps[current]}</p>
    </div>
  )
}

export function Question({ children, sub }: { children: ReactNode; sub?: ReactNode }) {
  return (
    <div className="grid gap-1">
      <h2 className="text-2xl font-extrabold tracking-[-0.02em] text-ink text-balance">{children}</h2>
      {sub && <p className="text-sm text-ink-secondary">{sub}</p>}
    </div>
  )
}

export function Label({ children, hint }: { children: ReactNode; hint?: string }) {
  return <p className="text-sm font-bold text-ink">{children}{hint && <span className="font-normal text-ink-secondary"> · {hint}</span>}</p>
}

/** 검색 결과 한 줄. 포스터·제목·장르·공연장·기간을 다 보여야 같은 제목의 재공연을 가른다. */
export function ShowCard({ show, selected, onClick, action }: { show: PerformanceSummary; selected?: boolean; onClick?: () => void; action?: ReactNode }) {
  const body = (
    <>
      {/* `width`/`height`는 비율을 미리 알려 포스터가 늦게 와도 줄이 덜컹이지 않게 한다.
          검색 결과는 스무 줄까지 오므로 화면 밖 포스터는 지연 로드한다. */}
      {show.posterUrl ? <img src={show.posterUrl} alt="" width={48} height={64} loading="lazy" decoding="async" className="h-16 w-12 shrink-0 rounded-sm bg-soft object-cover" /> : <span className="h-16 w-12 shrink-0 rounded-sm bg-soft" aria-hidden="true" />}
      <span className="min-w-0 flex-1 text-left">
        {/* 제목은 자르지 않는다. KOPIS는 같은 공연을 지역마다 따로 두고 제목 **끝**에 `[부산]`처럼
            붙이는데, 한 줄로 자르면 바로 그 꼬리가 사라져 재공연끼리 가를 수 없다(Z 플립·큰 글꼴에서
            11자만 남았다). `truncate`(nowrap)는 min-content가 제목 전체 길이가 되어 카드를 컨테이너
            밖으로 벌리므로 쓰지 않는다 — 줄바꿈을 허용하면 그 문제도 없다. */}
        <span className="block break-words text-base font-bold text-ink [overflow-wrap:anywhere]">{performanceTitle(show.title, show.venueName)}</span>
        <span className="block text-xs text-ink-secondary">{show.genre} · {show.venueName}</span>
        <span className="block text-xs text-ink-secondary tabular-nums">{show.startsOn.replaceAll('-', '.')} ~ {show.endsOn.replaceAll('-', '.')}</span>
      </span>
      {action && <span className="shrink-0">{action}</span>}
    </>
  )
  /* `min-w-0` — 그리드·플렉스 항목의 기본 `min-width: auto`가 내용의 min-content를 그대로
     트랙 너비로 쓴다. 실제 KOPIS 제목('서초문화재단 X 르 보야즈 보칼레 앙상블 …')에서
     카드가 화면 밖으로 벌어지던 것을 막는다. 다만 이것은 카드가 그리드 항목 자신일 때만
     듣는다 — `<ul>` 안에서는 항목이 `<li>`라서, 제목 쪽에서도 같이 막는다(위 주석). */
  const frame = `flex w-full min-w-0 items-center gap-3 rounded-md border bg-surface p-3 ${selected ? 'border-ink' : 'border-line'}`
  return onClick ? <button type="button" onClick={onClick} className={`${frame} active:bg-soft`}>{body}</button> : <div className={frame}>{body}</div>
}

export function Stepper({ label, value, min = 1, max = 99, onChange }: { label: string; value: string; min?: number; max?: number; onChange: (next: string) => void }) {
  const n = Number(value)
  const step = (delta: number) => onChange(String(Math.min(max, Math.max(min, (Number.isFinite(n) ? n : min) + delta))))
  return (
    <div className="flex items-center rounded-pill border border-line bg-surface">
      <button type="button" aria-label={`${label} 줄이기`} className="grid size-11 place-items-center text-lg" onClick={() => step(-1)}>−</button>
      <input aria-label={label} type="text" inputMode="numeric" maxLength={String(max).length} value={value} onChange={(event) => onChange(limitText(event.target.value, String(max).length))} className="w-12 border-0 bg-transparent text-center text-base font-extrabold text-ink tabular-nums" />
      <button type="button" aria-label={`${label} 늘리기`} className="grid size-11 place-items-center text-lg" onClick={() => step(1)}>+</button>
    </div>
  )
}

/**
 * 층. 지하는 음수다(-10~99, `LIST-REG-008`). 예전 `type="number"` 칸은 삼성 키보드에서 한글
 * 자음이 들어갔고, 숫자 키패드에 `-`가 없어 지하층을 칠 수 없었다. 매수와 같은 −/+로 옮기고
 * 가운데 칸은 숫자와 맨 앞 `-`만 받는다. 비어 있을 때 +는 1층, −는 지하 1층에서 시작한다 —
 * 첫 누름이 0층이면 무엇이 바뀌었는지 알 수 없다.
 */
export function FloorStepper({ value, min = -10, max = 99, invalid, describedBy, onChange, onBlur }: {
  value: string; min?: number; max?: number; invalid?: boolean; describedBy?: string
  onChange: (next: string) => void; onBlur?: () => void
}) {
  const typed = /^-?\d+$/.test(value) ? Number(value) : null
  const step = (delta: number) => onChange(String(typed === null ? (delta > 0 ? 1 : -1) : Math.min(max, Math.max(min, typed + delta))))
  const clean = (raw: string) => (raw.trim().startsWith('-') ? '-' : '') + raw.replace(/\D/g, '').slice(0, 2)
  return (
    <div className={`flex items-center rounded-pill border bg-surface ${invalid ? 'border-red-700' : 'border-line'}`}>
      <button type="button" aria-label="층 내리기" className="grid size-11 place-items-center text-lg disabled:opacity-30" disabled={typed !== null && typed <= min} onClick={() => step(-1)}>−</button>
      <input aria-label="층" type="text" inputMode="numeric" maxLength={3} value={value} aria-invalid={invalid || undefined} aria-describedby={describedBy}
        onChange={(event) => onChange(clean(event.target.value))} onBlur={onBlur}
        className="w-12 border-0 bg-transparent text-center text-base font-extrabold text-ink tabular-nums" />
      <button type="button" aria-label="층 올리기" className="grid size-11 place-items-center text-lg disabled:opacity-30" disabled={typed !== null && typed >= max} onClick={() => step(1)}>+</button>
    </div>
  )
}

/**
 * 좌석 번호 칸 = 매수. 예전엔 "매수만큼 쉼표로 구분해서 입력" 한 칸이었다. 값은 여전히
 * 쉼표 문자열 하나(`draft.numbers`)라 검증·페이로드는 그대로다.
 *
 * 1매면 칸 하나가 위의 층·열 칸과 같은 전체 폭이고, 2매부터 같은 폭 칸을 모바일 2열(넓은 화면
 * 4열)로 줄바꿈한다. 예전 `auto-fill`은 1매에서도 칸이 5.5rem에 머물러 위아래 칸과 크기가 달랐다.
 * `onLeave`는 포커스가 칸 묶음을 벗어날 때만 부른다 — 1번 칸에서 2번 칸으로 옮기는 사이에
 * "모두 채워주세요"가 뜨면 아직 치는 중인 사람을 탓하게 된다.
 */
export function NumberCells({ label, value, count, invalid = false, onChange, onLeave }: {
  label: string; value: string; count: number; invalid?: boolean; onChange: (next: string) => void; onLeave?: () => void
}) {
  const cells = value.split(',').map((part) => part.trim())
  const size = Math.max(1, Math.min(count, 20))
  const shown = Array.from({ length: size }, (_, index) => cells[index] ?? '')
  const update = (index: number, next: string) => onChange(shown.map((cell, i) => (i === index ? next : cell)).join(', '))
  // 오류가 있으면 틀린 칸만 빨갛게 — 비었거나 양의 정수가 아닌 칸, 없으면 겹친 번호, 그것도 없으면 전부.
  const bad = shown.map((cell) => !/^[1-9]\d*$/.test(cell))
  const repeated = shown.map((cell) => shown.filter((other) => other === cell).length > 1)
  const marked = !invalid ? shown.map(() => false) : bad.some(Boolean) ? bad : repeated.some(Boolean) ? repeated : shown.map(() => true)
  return (
    <div className={`grid gap-2 ${size === 1 ? 'grid-cols-1' : 'grid-cols-2 sm:grid-cols-4'}`}
      onBlur={(event) => { if (!event.currentTarget.contains(event.relatedTarget as Node | null)) onLeave?.() }}>
      {shown.map((cell, index) => (
        <input key={index} aria-label={`${label} ${index + 1}`} inputMode="numeric" maxLength={6} value={cell} aria-invalid={marked[index] || undefined}
          onChange={(event) => update(index, limitText(event.target.value, 6))}
          className={`${marked[index] ? fieldClass.replace('border-line', 'border-red-700') : fieldClass} px-2 text-center`} />
      ))}
    </div>
  )
}

/** 타일로 바로 보여줄 최대 등급 수. 3줄(2열)까지는 화면을 밀어내지 않는다. */
const INLINE_GRADES = 6

/**
 * 켜고 끄는 칸 하나. `연석`·`가격제안 허용`이 네이티브 체크박스였는데, 칩과 타일로 채운
 * 화면에서 혼자 OS 모양으로 떠 있었고 터치 영역도 상자 크기(16px)였다. 칩과 같은 모양·
 * 같은 높이로 맞춘다 — `전달 방법`의 복수 선택 칩이 이미 같은 방식으로 체크를 그린다.
 */
export function ToggleChip({ label, on, onToggle, disabled }: { label: string; on: boolean; onToggle: (next: boolean) => void; disabled?: boolean }) {
  return (
    <button type="button" role="switch" aria-checked={on} disabled={disabled} className={chipClass(on)} onClick={() => onToggle(!on)}>
      {on && <CheckIcon className="size-4" />}{label}
    </button>
  )
}

export function GradePicker({ grades, value, error, onPick }: { grades: { name: string; faceValue: number }[]; value: string; error?: string; onPick: (name: string) => void }) {
  const unknown = value && !grades.some((grade) => grade.name === value)
  const picked = grades.find((grade) => grade.name === value)
  // 오류일 때 첫 타일에 `aria-invalid`를 건다 — `focusFirstError`가 잡을 수 있는 건 포커스되는
  // 요소뿐이고, 타일로 펼친 동안에는 셀렉트처럼 표시를 걸어 둘 칸 하나가 따로 없다.
  const row = (grade: { name: string; faceValue: number }, close?: () => void, invalid?: boolean) => (
    <button key={grade.name} type="button" role={close ? undefined : 'radio'} aria-checked={close ? undefined : grade.name === value} aria-pressed={close ? grade.name === value : undefined} aria-invalid={invalid ? true : undefined}
      className={`${tileClass(grade.name === value)} min-h-14 min-w-0`} onClick={() => { onPick(grade.name); close?.() }}>
      <span className="break-words text-base font-extrabold">{grade.name}</span>
      <span className={`text-xs tabular-nums ${grade.name === value ? 'opacity-80' : 'text-ink-secondary'}`}>{won(grade.faceValue)}</span>
    </button>
  )
  /* 등급 개수는 KOPIS가 정한다 — 2개일 수도, 내한공연처럼 VIP 패키지까지 붙어 12개일 수도 있다.
     그래서 컨트롤을 개수로 가른다. 몇 개 안 되면 타일로 펼쳐 한 번에 누르고(시트를 여는 탭이
     순손해다), 화면을 밀어낼 만큼 많아지면 그때만 시트로 접는다. 셀렉트로 두었던 동안에는
     2개짜리 공연에서도 OS 피커가 떴고, `option` 안의 정가는 긴 이름에서 잘려 사라졌다. */
  return (
    <div className="grid gap-2">
      {grades.length <= INLINE_GRADES
        ? <div className="grid grid-cols-2 gap-2" role="radiogroup" aria-label="좌석 등급">{grades.map((grade, index) => row(grade, undefined, index === 0 && Boolean(error)))}</div>
        : <PickerField label="좌석 등급" title="좌석 등급 고르기" text={picked ? `${picked.name} · ${won(picked.faceValue)}` : value} placeholder="등급을 골라주세요" invalid={Boolean(error)}>
            {(close) => <div className="grid grid-cols-2 gap-2">{grades.map((grade) => row(grade, close))}</div>}
          </PickerField>}
      {unknown && <p role="alert" className="text-sm text-red-800">티켓에서 읽은 등급 <b>{value}</b>은 이 공연 등급표에 없어요. 공연 등급을 다시 선택해주세요.</p>}
      {error && <p role="alert" className="text-sm text-red-800">{error}</p>}
    </div>
  )
}

export function SaleTypeTiles({ value, onPick, disabled }: { value: 'NORMAL' | 'DUTCH'; onPick: (next: 'NORMAL' | 'DUTCH') => void; disabled?: boolean }) {
  const options = [['NORMAL', '일반 판매'], ['DUTCH', '자동인하']] as const
  return (
    <div className="grid grid-cols-2 gap-3" role="radiogroup" aria-label="판매 방식">
      {options.map(([option, title]) => (
        <button key={option} type="button" role="radio" aria-checked={value === option} disabled={disabled} className={`${tileClass(value === option)} min-h-14 place-items-center`} onClick={() => onPick(option)}>
          <span className="text-base font-extrabold">{title}</span>
        </button>
      ))}
    </div>
  )
}

/**
 * 분을 `40분`·`4시간`·`36시간(1.5일)`·`60일`로. 하루~이틀은 시간과 날을 같이 적는다 — `1.5일`만으로는
 * 몇 시쯤인지 가늠이 안 되고, 이틀을 넘으면 시간 수(`1440시간`)가 오히려 읽히지 않는다.
 */
const aboutDuration = (minutes: number) => {
  if (minutes < 1) return `${Math.round(minutes * 60)}초`
  if (minutes < 60 && !Number.isInteger(minutes)) {
    const seconds = Math.round(minutes * 60)
    return `${Math.floor(seconds / 60)}분 ${seconds % 60}초`
  }
  if (minutes < 60) return `${minutes}분`
  const hours = `${Math.round(minutes / 6) / 10}시간`
  const days = `${Math.round(minutes / 144) / 10}일`
  return minutes >= 2880 ? days : minutes >= 1440 ? `${hours}(${days})` : hours
}
const intervalLabel = (every: number) => every < 1 ? `${Math.round(every * 60)}초` : every === 1440 ? '하루' : every % 1440 === 0 ? `${every / 1440}일` : every % 60 === 0 ? `${every / 60}시간` : `${every}분`

/**
 * 자동인하 결과를 문장과 막대로. 숫자 네 개를 조합해 머릿속으로 그리게 하지 않는다. 판매자가 알고 싶은
 * 것은 "언제 얼마까지 내려가나"라 그 한 줄을 굵게 맨 위에 두고, 간격·폭은 그 아래 요약으로 내린다.
 * 회차 시각을 알면 공연 시작 전에 최저가에 못 닿는지도 말한다 — 그 뒤로는 팔 수 없다.
 */
export function DutchPreview({ startPrice, floorPrice, stepAmount, stepIntervalMin, session, now }: {
  startPrice: string; floorPrice: string; stepAmount: string; stepIntervalMin: string
  /** 회차 시작(한국시 `YYYY-MM-DDTHH:mm`). 없으면 공연 시작과 비교하지 않는다. */
  session?: string; now?: number
}) {
  const plan = dutchSchedule(startPrice, floorPrice, stepAmount, stepIntervalMin, session, now)
  if (!plan) return null
  const { start, floor, step, every, drops, minutes, priceAtSession } = plan
  return (
    <div className="grid gap-1 rounded-md bg-green-soft p-3 text-sm text-ink" role="status">
      {drops === 0
        ? <p className="text-base font-extrabold">시작가와 최저가가 같아 가격이 내려가지 않아요.</p>
        : <>
          <p className="text-base font-extrabold text-balance">약 {aboutDuration(minutes)} 뒤 최저가 {won(floor)}까지 내려가요</p>
          <p className="text-ink-secondary tabular-nums">{intervalLabel(every)}마다 {won(step)}씩 · {drops}번 내려요</p>
          {priceAtSession !== null && <p className="font-bold">공연 시작 전에는 최저가에 닿지 않아요. 시작할 때 약 {won(priceAtSession)}이에요.</p>}
        </>}
      <div className="mt-1 h-2 rounded-pill bg-[linear-gradient(to_right,var(--color-ink),var(--color-brand-green))]" aria-hidden="true" />
      <div className="flex justify-between text-xs text-ink-secondary tabular-nums" aria-hidden="true"><span>{won(start)}</span><span>{won(floor)}</span></div>
    </div>
  )
}
