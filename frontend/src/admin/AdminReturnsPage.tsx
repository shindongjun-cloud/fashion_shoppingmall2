import { useEffect, useState } from 'react'
import { can } from '../api/admin'
import { useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import type { Page } from '../api/admin'
import { REFUND_STATUS_LABEL } from '../api/order'
import {
  CLAIM_ITEM_STATUS, PICKUP_STATUS, STAGES, fetchReturnCounts, fetchReturns, type ReturnRow, type ReturnStage,
} from '../api/claim'
import { Pager, SearchPanel } from './orderUi'
import { shortDt, useOrderQuery, won, type KeywordOption } from './orderQuery'
import ReturnDetailPanel from './ReturnDetailPanel'
import UnrequestedReturnsPanel from './UnrequestedReturnsPanel'
import type { AdminCtx } from './useAdmin'

const KEYWORDS: KeywordOption[] = [
  { value: 'ANY', label: '클레임·주문·회수번호', placeholder: 'C2026… / 20261206-… / RT… / 회수 송장 (앞부분만 넣어도 돼요)' },
]

// 반품관리 · 교환관리 (카페24 참고). 단계 탭 → 줄을 누르면 처리 패널(회수·도착·검수·판정·환불/교환 출고·반송)
export default function AdminReturnsPage({ action }: { action: 'RETURN' | 'EXCHANGE' }) {
  const { me } = useOutletContext<AdminCtx>()
  const [params, setParams] = useSearchParams()
  const [query, setQuery] = useOrderQuery()
  const stage = params.get('stage') ?? 'ALL'
  const [data, setData] = useState<Page<ReturnRow> | null>(null)
  const [counts, setCounts] = useState<Partial<Record<ReturnStage, number>>>({})
  const [error, setError] = useState<string[] | null>(null)
  const [open, setOpen] = useState<string | null>(null)
  const [reloadKey, setReloadKey] = useState(0)
  const queryKey = JSON.stringify(query)
  const canJudge = can(me, 'claim.judge')   // 서버 AdminReturnService.JUDGE_ROLES
  const label = action === 'RETURN' ? '반품' : '교환'

  useEffect(() => {
    let alive = true
    const q = JSON.parse(queryKey)
    fetchReturns({ action, stage, from: q.from, to: q.to, keyword: q.keyword, page: q.page, size: q.size }).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.problems : ['목록을 불러오지 못했어요']) } },
    )
    fetchReturnCounts(action).then((c) => { if (alive) setCounts(Object.fromEntries(c.map((x) => [x.stage, x.count]))) }, () => {})
    return () => { alive = false }
  }, [action, stage, queryKey, reloadKey])

  const switchStage = (s: string) => {
    const p = new URLSearchParams(params)
    if (s === 'ALL') p.delete('stage'); else p.set('stage', s)
    p.delete('page')
    setParams(p)
    setOpen(null)
  }
  const total = Object.values(counts).reduce((a, b) => a + (b ?? 0), 0)
  const rows = data?.items ?? []

  return (
    <section>
      <h1 className="admin-title">{label} 관리</h1>
      <p className="admin-muted">
        고객이 마이페이지에서 신청한 {label}이에요. 회수 송장 → 수거 완료 → 도착 → 검수 → 판정 → {action === 'RETURN' ? '환불' : '교환품 출고'} 순서로 처리해요.
        {action === 'EXCHANGE' && ' 교환품은 원래 상품을 수거한 뒤에 보낼 수 있어요.'}
      </p>
      <div className="order-tabs" role="tablist">
        {STAGES.map((s) => (
          <button key={s.value} type="button" role="tab" aria-selected={stage === s.value} className={stage === s.value ? 'on' : ''}
            onClick={() => switchStage(s.value)}>
            {s.label} <small>{s.value === 'ALL' ? total : counts[s.value as ReturnStage] ?? 0}</small>
          </button>
        ))}
      </div>
      {action === 'RETURN' && <UnrequestedReturnsPanel canHandle={can(me, 'claim.handle')} onLinked={() => setReloadKey((k) => k + 1)} />}
      <SearchPanel query={query} onSearch={setQuery} dateLabel="신청일" keywordOptions={KEYWORDS} />
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead>
            <tr>
              <th>신청일 / 클레임번호</th>
              <th>주문번호 / 주문자</th>
              <th>상품</th>
              <th>사유</th>
              <th>회수</th>
              <th>상품 상태</th>
              <th className="num">{action === 'RETURN' ? '예상 / 환불' : '차감'}</th>
              <th>단계</th>
            </tr>
          </thead>
          <tbody>
            {data && rows.length === 0 && <tr><td colSpan={8} className="admin-empty">{label} 신청이 없어요.</td></tr>}
            {rows.map((r) => (
              <RowView key={r.claimNo} r={r} open={open === r.claimNo} onToggle={() => setOpen(open === r.claimNo ? null : r.claimNo)}
                canJudge={canJudge} onChanged={() => setReloadKey((k) => k + 1)} />
            ))}
          </tbody>
        </table>
      </div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => setQuery({ page: p })} />}
    </section>
  )
}

const STAGE_LABEL: Record<string, string> = Object.fromEntries(STAGES.map((s) => [s.value, s.label]))

function RowView({ r, open, onToggle, canJudge, onChanged }: {
  r: ReturnRow; open: boolean; onToggle: () => void; canJudge: boolean; onChanged: () => void
}) {
  const statuses = (r.itemStatuses ?? '').split(',').filter(Boolean)
  return (
    <>
      <tr className={open ? 'row-open' : ''} onClick={onToggle} style={{ cursor: 'pointer' }}>
        <td>{shortDt(r.requestedAt)}<br /><button type="button" className="btn-link mono">{r.claimNo}</button></td>
        <td className="mono">{r.orderNo}<br /><small className="admin-muted">{r.ordererName}</small></td>
        <td>{r.orderName}{r.itemCount > 1 && <small className="admin-muted"> 외 {r.itemCount - 1}개</small>}</td>
        <td>{r.reasonName ?? '-'}<br /><small className={r.sellerFault ? 'fault-seller' : 'fault-customer'}>{r.sellerFault ? '판매자 사유' : '고객 사유'}</small></td>
        <td>{PICKUP_STATUS[r.pickupStatus ?? ''] ?? '-'}{r.trackingNo && <><br /><small className="mono">{r.trackingNo}</small></>}</td>
        <td>{statuses.map((s, i) => <span key={i} className="ship-status">{CLAIM_ITEM_STATUS[s] ?? s}</span>)}</td>
        <td className="num">
          {r.action === 'RETURN' ? <>{won(r.quotedRefund)}{r.refundAmount !== null && <><br /><small>{won(r.refundAmount)} · {REFUND_STATUS_LABEL[r.refundStatus ?? ''] ?? r.refundStatus}</small></>}</> : '-'}
        </td>
        <td>
          <span className={`stage stage-${r.stage.toLowerCase()}`}>{STAGE_LABEL[r.stage] ?? r.stage}</span>
          {r.objectionDue && r.stage === 'REJECTED' && <><br /><small className="admin-muted">이의 기한 {r.objectionDue}</small></>}
        </td>
      </tr>
      {open && (
        <tr className="work-row"><td colSpan={8}>
          <ReturnDetailPanel claimNo={r.claimNo} canJudge={canJudge} onChanged={onChanged} />
        </td></tr>
      )}
    </>
  )
}
