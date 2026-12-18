// 관리자 검색 화면 공통 부품 (카페24 검색 표 모양): 왼쪽 회색 칸 + 오른쪽 입력, 기간 빠른 버튼, 결과 머리줄
import type { ReactNode } from 'react'
import { daysAgo, monthsAgo } from './orderQuery'

export function SearchBox({ children, onSearch, onReset }: { children: ReactNode; onSearch: () => void; onReset?: () => void }) {
  return (
    <form className="order-search" onSubmit={(e) => { e.preventDefault(); onSearch() }}>
      {children}
      <div className="order-search-actions">
        <button type="submit" className="btn-dark">검색</button>
        {onReset && <button type="button" className="btn-sub" onClick={onReset}>초기화</button>}
      </div>
    </form>
  )
}

export function SearchRow({ label, children, help }: { label: ReactNode; children: ReactNode; help?: string }) {
  return (
    <div className="order-search-row">
      <span className="order-search-label">{label}</span>
      <div className="order-search-field">{children}{help && <small className="admin-muted">{help}</small>}</div>
    </div>
  )
}

const QUICK: [string, () => string][] = [
  ['오늘', () => daysAgo(0)], ['3일', () => daysAgo(2)], ['7일', () => daysAgo(6)], ['1개월', () => monthsAgo(1)], ['3개월', () => monthsAgo(3)],
]

/** 기간: 빠른 버튼(오늘·3일·7일·1개월·3개월, 끝 = 오늘) + 날짜 두 칸 */
export function PeriodField({ from, to, onChange, quick = QUICK.map((q) => q[0]) }: {
  from: string; to: string; onChange: (from: string, to: string) => void; quick?: string[]
}) {
  const today = daysAgo(0)
  return (
    <>
      <div className="quick-dates">
        {QUICK.filter((q) => quick.includes(q[0])).map(([label, f]) => (
          <button key={label} type="button" className={from === f() && to === today ? 'on' : ''} onClick={() => onChange(f(), today)}>{label}</button>
        ))}
      </div>
      <input type="date" value={from} onChange={(e) => onChange(e.target.value, to)} aria-label="시작일" />
      <span>~</span>
      <input type="date" value={to} onChange={(e) => onChange(from, e.target.value)} aria-label="종료일" />
    </>
  )
}

/** 목록 머리줄: [총 n건] + 오른쪽 도구 */
export function ListHead({ total, unit = '건', children }: { total: number | null; unit?: string; children?: ReactNode }) {
  return (
    <div className="order-list-head">
      <span>[검색 결과 <b className="num-blue">{total ?? '-'}</b>{unit}]</span>
      <div className="list-tools">{children}</div>
    </div>
  )
}
