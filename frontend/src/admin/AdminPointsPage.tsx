import { useCallback, useEffect, useState } from 'react'
import { can } from '../api/admin'
import { useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import { POINT_EDIT_ROLES, deductPoints, fetchMemberPoints, grantPoints, searchPoints, type LedgerRow, type MemberPoints, type PendingPointRow, type PointSearch } from '../api/benefit'
import { daysAgo, shortDt } from './orderQuery'
import { Pager } from './orderUi'
import { ListHead, PeriodField, SearchBox, SearchRow } from './searchUi'
import type { AdminCtx } from './useAdmin'

const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.problems.join(' / ') : fallback)

// 회원 적립금 관리 (카페24 "회원 적립금 관리" 참고): 검색(회원번호·기간·구분) → 조회 기간 통계 → 가용(원장)·미가용(적립 예정) 내역.
// 회원을 고르면 위에 그 회원의 잔고·지급·차감·적립 건이 나와요. 엑셀 내려받기는 없어요(AD-75), 일괄 지급은 설계에서 뺐어요(운영 방식 14)
const TX_TYPES: [string, string][] = [['', '전체'], ['EARN_CONFIRM', '적립 확정'], ['USE', '사용'], ['USE_RESTORE', '사용 복원'], ['ADMIN_DEDUCT', '관리자 차감'],
  ['CLAWBACK', '회수'], ['EXPIRE', '소멸'], ['WITHDRAW_VOID', '탈퇴 소멸']]
const EARN_TYPES: [string, string][] = [['', '전체'], ['PURCHASE', '구매'], ['REVIEW', '리뷰']]

export default function AdminPointsPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = can(me, POINT_EDIT_ROLES)
  const [params, setParams] = useSearchParams()
  const memberId = Number(params.get('member') ?? '') || null
  const tab = params.get('tab') === 'PENDING' ? 'PENDING' : 'AVAILABLE'
  const [f, setF] = useState({ member: memberId ? String(memberId) : '', from: params.get('from') ?? daysAgo(29), to: params.get('to') ?? daysAgo(0), type: params.get('type') ?? '' })
  const [data, setData] = useState<PointSearch | null>(null)
  const [m, setM] = useState<MemberPoints | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [mode, setMode] = useState<'grant' | 'deduct'>('grant')
  const [amount, setAmount] = useState('')
  const [type, setType] = useState('COMPENSATION')
  const [reason, setReason] = useState('')
  const key = params.toString()

  const load = useCallback(() => {
    const p = Object.fromEntries(new URLSearchParams(key))
    searchPoints({ from: daysAgo(29), to: daysAgo(0), ...p, memberId: p.member }).then((d) => { setData(d); setMsg(null) },
      (e) => { setData(null); setMsg({ ok: false, text: errText(e, '불러오지 못했어요') }) })
    const mid = Number(p.member ?? '') || null
    if (mid) fetchMemberPoints(mid).then(setM, (e) => { setM(null); setMsg({ ok: false, text: errText(e, '회원을 불러오지 못했어요') }) })
  }, [key])
  useEffect(load, [load])

  const apply = (over: Record<string, string> = {}) => {
    const next: Record<string, string> = {}
    Object.entries({ ...f, member: f.member.replace(/\D/g, ''), tab: tab === 'PENDING' ? 'PENDING' : '', ...over }).forEach(([k, v]) => { if (v) next[k] = v })
    setParams(next)
  }

  const submit = () => {
    if (!memberId) return
    const p = mode === 'grant' ? grantPoints(memberId, Number(amount), type, reason.trim()) : deductPoints(memberId, Number(amount), reason.trim())
    p.then(() => { setMsg({ ok: true, text: mode === 'grant' ? `${Number(amount).toLocaleString()}P를 지급했어요` : `${Number(amount).toLocaleString()}P를 차감했어요` }); setAmount(''); setReason(''); load() },
      (e) => setMsg({ ok: false, text: errText(e, '처리하지 못했어요') }))
  }
  const s = data?.summary
  const types = tab === 'PENDING' ? EARN_TYPES : TX_TYPES

  return (
    <section>
      <h1 className="admin-title">회원 적립금 관리</h1>
      <SearchBox onSearch={() => apply()} onReset={() => { setF({ member: '', from: daysAgo(29), to: daysAgo(0), type: '' }); setParams({}) }}>
        <SearchRow label="회원번호" help="비우면 전체 회원"><input className="short" value={f.member} onChange={(e) => setF({ ...f, member: e.target.value })} placeholder="#12" /></SearchRow>
        <SearchRow label="기간"><PeriodField from={f.from} to={f.to} onChange={(a, b) => setF({ ...f, from: a, to: b })} /></SearchRow>
        <SearchRow label="구분">
          <select value={f.type} onChange={(e) => setF({ ...f, type: e.target.value })}>{types.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select>
        </SearchRow>
      </SearchBox>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}

      {memberId && m && m.memberId === memberId && (
        <div className="todo-card">
          <h2>{m.memberName ?? '-'} <small>#{m.memberId} 회원의 적립금</small></h2>
          <div className="todo-grid">
            <div className="todo-tile done"><span>보유(가용)</span><b>{m.balance.toLocaleString()}P</b></div>
            <div className="todo-tile done"><span>적립 예정(미가용)</span><b>{m.pending.toLocaleString()}P</b></div>
          </div>
          {canEdit && (
            <div className="pack-form point-form">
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
          <h3 className="sub-title">적립 건</h3>
          <div className="admin-table-wrap flat">
            <table className="admin-table">
              <thead><tr><th>구분</th><th className="num">적립</th><th className="num">남음</th><th>상태</th><th>만료</th><th>근거</th></tr></thead>
              <tbody>
                {m.earnings.length === 0 && <tr><td colSpan={6} className="admin-empty">적립 건이 없어요.</td></tr>}
                {m.earnings.map((e) => (
                  <tr key={e.id}><td>{e.type}</td><td className="num">{e.amount.toLocaleString()}</td><td className="num">{e.remaining.toLocaleString()}</td>
                    <td>{e.status}</td><td className="mono">{e.expiresAt ? e.expiresAt.slice(0, 10) : '-'}</td><td>{e.orderNo ?? e.reason}</td></tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      <h2 className="section-title">조회 기간 적립금 통계</h2>
      <div className="admin-table-wrap">
        <table className="admin-table stat-table">
          <thead>
            <tr><th colSpan={3}>가용 적립금</th><th>미가용 적립금 (적립 예정)</th></tr>
            <tr><th>증가</th><th>차감</th><th>합계</th><th>증가</th></tr>
          </thead>
          <tbody>
            <tr>
              <td className="num">{s ? s.availableIn.toLocaleString() : '-'}P</td>
              <td className="num">{s ? s.availableOut.toLocaleString() : '-'}P</td>
              <td className="num"><b>{s ? s.availableNet.toLocaleString() : '-'}P</b></td>
              <td className="num">{s ? `${s.pendingIn.toLocaleString()}P (${s.pendingCount}건)` : '-'}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <h2 className="section-title">회원 적립금 내역</h2>
      <div className="order-tabs">
        <button type="button" className={tab === 'AVAILABLE' ? 'on' : ''} onClick={() => { setF({ ...f, type: '' }); apply({ tab: '', type: '', page: '' }) }}>가용 적립금</button>
        <button type="button" className={tab === 'PENDING' ? 'on' : ''} onClick={() => { setF({ ...f, type: '' }); apply({ tab: 'PENDING', type: '', page: '' }) }}>미가용 적립금</button>
      </div>
      <ListHead total={data?.total ?? null} />
      {tab === 'AVAILABLE'
        ? <LedgerTable rows={data?.ledger ?? []} showMember={!memberId} onMember={(id) => { setF({ ...f, member: String(id) }); apply({ member: String(id) }) }} />
        : <PendingTable rows={data?.pending ?? []} />}
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => apply({ page: String(p) })} />}
      <p className="admin-muted">가용 = 확정돼서 쓸 수 있는 적립금(원장). 미가용 = 구매 확정·리뷰 게시 전이라 아직 못 쓰는 적립 예정이에요.</p>
    </section>
  )
}

function PendingTable({ rows }: { rows: PendingPointRow[] }) {
  return (
    <div className="admin-table-wrap">
      <table className="admin-table">
        <thead><tr><th>일시</th><th>회원</th><th>구분</th><th className="num">적립 예정</th><th>주문</th><th>상태</th></tr></thead>
        <tbody>
          {rows.length === 0 && <tr><td colSpan={6} className="admin-empty">검색된 적립 예정 내역이 없어요.</td></tr>}
          {rows.map((r, i) => (
            <tr key={i}>
              <td className="mono">{shortDt(r.at)}</td>
              <td>{r.memberName ?? '-'} #{r.memberId}</td>
              <td>{r.type}</td>
              <td className="num">+{r.amount.toLocaleString()}</td>
              <td className="mono">{r.orderNo ?? r.reason ?? '-'}</td>
              <td>{r.status}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function LedgerTable({ rows, showMember, onMember }: { rows: LedgerRow[]; showMember: boolean; onMember?: (id: number) => void }) {
  return (
    <div className="admin-table-wrap">
      <table className="admin-table">
        <thead><tr><th>일시</th>{showMember && <th>회원</th>}<th>구분</th><th className="num">변동</th><th className="num">잔고</th><th>사유 / 주문</th><th>처리</th></tr></thead>
        <tbody>
          {rows.length === 0 && <tr><td colSpan={showMember ? 7 : 6} className="admin-empty">검색된 회원 적립금 내역이 없어요.</td></tr>}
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
