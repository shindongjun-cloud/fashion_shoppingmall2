import { useCallback, useEffect, useState } from 'react'
import { useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import { POINT_EDIT_ROLES, deductPoints, fetchMemberPoints, fetchPointLedger, grantPoints, type LedgerRow, type MemberPoints } from '../api/benefit'
import { shortDt } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.problems.join(' / ') : fallback)

// 적립금 관리 (카페24 "적립금 관리" 참고): 회원 번호로 조회 → 잔고·적립 건·내역, 지급·차감. 회원을 고르지 않으면 전체 최근 내역
export default function AdminPointsPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = !!me && POINT_EDIT_ROLES.includes(me.roleCode)
  const [params, setParams] = useSearchParams()
  const memberId = Number(params.get('member') ?? '') || null
  const [input, setInput] = useState(memberId ? String(memberId) : '')
  const [recent, setRecent] = useState<LedgerRow[]>([])
  const [m, setM] = useState<MemberPoints | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [mode, setMode] = useState<'grant' | 'deduct'>('grant')
  const [amount, setAmount] = useState('')
  const [type, setType] = useState('COMPENSATION')
  const [reason, setReason] = useState('')

  const load = useCallback(() => {
    if (memberId) fetchMemberPoints(memberId).then((d) => { setM(d); setMsg(null) }, (e) => { setM(null); setMsg({ ok: false, text: errText(e, '불러오지 못했어요') }) })
    else fetchPointLedger().then(setRecent, () => setRecent([]))
  }, [memberId])
  useEffect(load, [load])

  const submit = () => {
    if (!memberId) return
    const p = mode === 'grant' ? grantPoints(memberId, Number(amount), type, reason.trim()) : deductPoints(memberId, Number(amount), reason.trim())
    p.then(() => { setMsg({ ok: true, text: mode === 'grant' ? `${Number(amount).toLocaleString()}P를 지급했어요` : `${Number(amount).toLocaleString()}P를 차감했어요` }); setAmount(''); setReason(''); load() },
      (e) => setMsg({ ok: false, text: errText(e, '처리하지 못했어요') }))
  }

  return (
    <section>
      <h1 className="admin-title">적립금 관리</h1>
      <form className="scan-form" onSubmit={(e) => { e.preventDefault(); setParams(input.trim() ? { member: input.trim() } : {}) }}>
        <input value={input} onChange={(e) => setInput(e.target.value)} placeholder="회원 번호 (회원 관리에서 확인)" />
        <button type="submit" className="btn-dark">조회</button>
        {memberId && <button type="button" className="btn-sub" onClick={() => { setInput(''); setParams({}) }}>전체 내역</button>}
      </form>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}

      {memberId && m && <>
        <div className="benefit-summary admin">
          <div><span>회원</span><strong>{m.memberName ?? '-'} <small>#{m.memberId}</small></strong></div>
          <div><span>보유</span><strong>{m.balance.toLocaleString()}P</strong></div>
          <div><span>적립 예정</span><strong>{m.pending.toLocaleString()}P</strong></div>
        </div>
        {canEdit && (
          <div className="pack-form">
            <select value={mode} onChange={(e) => setMode(e.target.value as 'grant' | 'deduct')}><option value="grant">지급</option><option value="deduct">차감</option></select>
            {mode === 'grant' && <select value={type} onChange={(e) => setType(e.target.value)}>
              <option value="COMPENSATION">보상</option><option value="EVENT">이벤트</option><option value="ADMIN">관리자</option>
            </select>}
            <input type="number" min={1} value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="포인트" />
            <input value={reason} onChange={(e) => setReason(e.target.value)} placeholder="사유 (필수, 고객에게도 보여요)" style={{ minWidth: 240 }} />
            <button type="button" className="btn-dark" disabled={!amount || !reason.trim()} onClick={submit}>{mode === 'grant' ? '지급' : '차감'}</button>
            <small className="admin-muted">지급은 바로 쓸 수 있고 6개월 뒤 소멸 · 1회 50,000P까지 · 차감은 만료가 가까운 적립부터</small>
          </div>
        )}
        <div className="work-grid">
          <div className="work-step">
            <h3>적립 건</h3>
            <table className="pick-table">
              <thead><tr><th>구분</th><th className="num">적립</th><th className="num">남음</th><th>상태</th><th>만료</th><th>근거</th></tr></thead>
              <tbody>
                {m.earnings.length === 0 && <tr><td colSpan={6} className="admin-muted">적립 건이 없어요.</td></tr>}
                {m.earnings.map((e) => (
                  <tr key={e.id}><td>{e.type}</td><td className="num">{e.amount.toLocaleString()}</td><td className="num">{e.remaining.toLocaleString()}</td>
                    <td>{e.status}</td><td className="mono">{e.expiresAt ? e.expiresAt.slice(0, 10) : '-'}</td><td>{e.orderNo ?? e.reason}</td></tr>
                ))}
              </tbody>
            </table>
          </div>
          <div className="work-step">
            <h3>내역</h3>
            <LedgerTable rows={m.ledger} showMember={false} />
          </div>
        </div>
      </>}

      {!memberId && <>
        <h2 className="sub-title">최근 적립금 내역 (전체)</h2>
        <LedgerTable rows={recent} showMember onMember={(id) => { setInput(String(id)); setParams({ member: String(id) }) }} />
      </>}
    </section>
  )
}

function LedgerTable({ rows, showMember, onMember }: { rows: LedgerRow[]; showMember: boolean; onMember?: (id: number) => void }) {
  return (
    <div className="admin-table-wrap">
      <table className="admin-table order-table">
        <thead><tr><th>일시</th>{showMember && <th>회원</th>}<th>구분</th><th className="num">변동</th><th className="num">잔고</th><th>사유 / 주문</th><th>처리</th></tr></thead>
        <tbody>
          {rows.length === 0 && <tr><td colSpan={showMember ? 7 : 6} className="admin-empty">내역이 없어요.</td></tr>}
          {rows.map((r, i) => (
            <tr key={i}>
              <td className="mono">{shortDt(r.at)}</td>
              {showMember && <td><button type="button" className="btn-link" onClick={() => onMember?.(r.memberId)}>{r.memberName ?? '-'} #{r.memberId}</button></td>}
              <td>{r.type}</td>
              <td className={`num ${r.change < 0 ? 'fault-seller' : ''}`}>{r.change > 0 ? '+' : ''}{r.change.toLocaleString()}</td>
              <td className="num">{r.balanceAfter.toLocaleString()}</td>
              <td>{r.reason}{r.orderNo && <small className="admin-muted mono"> · {r.orderNo}</small>}</td>
              <td>{r.by}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
