import type { ReactNode } from 'react'

/** 원본 `.bubble` — `bubble bot` = 상대(peer), `bubble user` = 나(me). */
export default function Bubble({
  from,
  className,
  children,
}: {
  from: 'me' | 'peer'
  className?: string
  children: ReactNode
}) {
  const tone =
    from === 'me'
      ? 'ml-auto rounded-tr-sm bg-ink text-surface'
      : 'rounded-tl-sm border border-line bg-surface text-ink'

  return (
    <div
      data-from={from}
      className={`max-w-[84%] rounded-lg px-3.5 py-3 text-sm leading-relaxed ${tone} ${className ?? ''}`}
    >
      {children}
    </div>
  )
}
// CI 범위 측정용(병합하지 않는다)
