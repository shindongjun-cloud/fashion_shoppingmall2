// 관리자 주문 화면 공통 부품 (카페24 "배송 준비중 관리" 틀 참고): 검색 상자, 결과 안내, 쪽 넘기기, 표시 도우미
import { useState, type FormEvent } from 'react'
import type { BulkResult, OrderQuery } from '../api/adminOrder'
import { daysAgo, dueInfo, monthsAgo, type KeywordOption } from './orderQuery'

/** 출고 기한 표시: 지남·오늘은 빨강, 내일은 주황 (법정 3영업일, 법 15조①) */
export function DueBadge({ due }: { due: string | null }) {
  if (!due) return <span className="admin-muted">-</span>
  const { label, cls } = dueInfo(due)
  return <span className={cls} title={`출고 기한 ${due}`}>{label}<small>{due.slice(5)}</small></span>
}

const QUICK: { label: string; from: () => string | undefined }[] = [
  { label: '전체', from: () => undefined },
  { label: '오늘', from: () => daysAgo(0) },
  { label: '어제', from: () => daysAgo(1) },
  { label: '3일', from: () => daysAgo(2) },
  { label: '7일', from: () => daysAgo(6) },
  { label: '15일', from: () => daysAgo(14) },
  { label: '1개월', from: () => monthsAgo(1) },
  { label: '3개월', from: () => monthsAgo(3) },
]

/** 기간 + 검색어 상자. dateLabel: '결제일' 또는 '출고 지시일' */
export function SearchPanel({ query, onSearch, dateLabel, keywordOptions }: {
  query: OrderQuery
  onSearch: (q: OrderQuery) => void
  dateLabel: string
  keywordOptions: KeywordOption[]
}) {
  const [from, setFrom] = useState(query.from ?? '')
  const [to, setTo] = useState(query.to ?? '')
  const [type, setType] = useState(query.keywordType ?? keywordOptions[0].value)
  const [keyword, setKeyword] = useState(query.keyword ?? '')
  const option = keywordOptions.find((o) => o.value === type) ?? keywordOptions[0]

  const quick = (f: () => string | undefined, label: string) => {
    const start = f()
    setFrom(start ?? '')
    setTo(start ? (label === '어제' ? daysAgo(1) : daysAgo(0)) : '')
  }
  const active = (label: string) => {
    if (label === '전체') return !from && !to
    const q = QUICK.find((x) => x.label === label)!
    return from === q.from() && to === (label === '어제' ? daysAgo(1) : daysAgo(0))
  }
  const submit = (e: FormEvent) => {
    e.preventDefault()
    onSearch({ from: from || undefined, to: to || undefined, keywordType: type, keyword: keyword.trim() || undefined, page: 1 })
  }
  const reset = () => {
    setFrom(''); setTo(''); setType(keywordOptions[0].value); setKeyword('')
    onSearch({ from: undefined, to: undefined, keywordType: undefined, keyword: undefined, page: 1 })
  }

  return (
    <form className="order-search" onSubmit={submit}>
      <div className="order-search-row">
        <label className="order-search-label">기간 <small>({dateLabel})</small></label>
        <div className="order-search-field">
          <div className="quick-dates">
            {QUICK.map((q) => (
              <button key={q.label} type="button" className={active(q.label) ? 'on' : ''} onClick={() => quick(q.from, q.label)}>{q.label}</button>
            ))}
          </div>
          <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} aria-label="시작일" />
          <span>~</span>
          <input type="date" value={to} onChange={(e) => setTo(e.target.value)} aria-label="종료일" />
        </div>
      </div>
      <div className="order-search-row">
        <label className="order-search-label">검색어</label>
        <div className="order-search-field">
          <select value={type} onChange={(e) => setType(e.target.value)} aria-label="검색어 종류">
            {keywordOptions.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
          <input className="order-keyword" value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder={option.placeholder} />
        </div>
      </div>
      <div className="order-search-actions">
        <button type="submit" className="btn-dark">검색</button>
        <button type="button" className="btn-sub" onClick={reset}>초기화</button>
      </div>
    </form>
  )
}

/** 목록 위 오른쪽: 정렬 + 몇 개씩 보기 */
export function ListTools({ query, onChange, sorts }: {
  query: OrderQuery
  onChange: (q: OrderQuery) => void
  sorts: { value: string; label: string }[]
}) {
  return (
    <div className="list-tools">
      <select value={query.sort ?? sorts[0].value} onChange={(e) => onChange({ sort: e.target.value, page: 1 })} aria-label="정렬">
        {sorts.map((s) => <option key={s.value} value={s.value}>{s.label}</option>)}
      </select>
      <select value={query.size ?? 20} onChange={(e) => onChange({ size: Number(e.target.value), page: 1 })} aria-label="몇 개씩 보기">
        {[20, 50, 100].map((n) => <option key={n} value={n}>{n}개씩 보기</option>)}
      </select>
    </div>
  )
}

export function Pager({ page, totalPages, onGo }: { page: number; totalPages: number; onGo: (p: number) => void }) {
  if (totalPages <= 1) return null
  return (
    <div className="admin-pager">
      <button type="button" disabled={page <= 1} onClick={() => onGo(page - 1)}>이전</button>
      <span>{page} / {totalPages}</span>
      <button type="button" disabled={page >= totalPages} onClick={() => onGo(page + 1)}>다음</button>
    </div>
  )
}

/** 여러 건 처리 결과: 성공 N건 / 실패 M건(이유) */
export function BulkResultBox({ result, onClose }: { result: { title: string; r: BulkResult } | null; onClose: () => void }) {
  if (!result) return null
  const { title, r } = result
  return (
    <div className={r.failed.length ? 'bulk-result has-fail' : 'bulk-result'} role="status">
      <div className="bulk-result-head">
        <strong>{title}: 성공 {r.succeeded.length}건{r.failed.length > 0 && ` / 실패 ${r.failed.length}건`}</strong>
        <button type="button" onClick={onClose} aria-label="닫기">×</button>
      </div>
      {r.succeeded.length > 0 && <p className="admin-muted">{r.succeeded.join(' · ')}</p>}
      {r.failed.length > 0 && (
        <ul>{r.failed.map((f) => <li key={f.key}><b>{f.key}</b> {f.message}</li>)}</ul>
      )}
    </div>
  )
}

/** 사유 입력 창 (배송 보류·출고 취소) */
export function ReasonDialog({ title, help, onSubmit, onCancel, busy }: {
  title: string
  help: string
  onSubmit: (reason: string) => void
  onCancel: () => void
  busy: boolean
}) {
  const [reason, setReason] = useState('')
  return (
    <div className="reason-dialog" role="dialog" aria-label={title}>
      <strong>{title}</strong>
      <p className="admin-muted">{help}</p>
      <textarea value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} placeholder="사유 (필수, 300자까지)" autoFocus />
      <div className="reason-dialog-actions">
        <button type="button" className="btn-dark" disabled={busy || !reason.trim()} onClick={() => onSubmit(reason.trim())}>확인</button>
        <button type="button" className="btn-sub" onClick={onCancel}>닫기</button>
      </div>
    </div>
  )
}
