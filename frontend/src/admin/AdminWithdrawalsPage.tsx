import { useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import { WITHDRAW_REASON, WITHDRAWAL_STATUS, fetchWithdrawals, type WithdrawalRow } from '../api/stats'
import { monthsAgo, shortDt, ymd } from './orderQuery'

// 탈퇴 회원 관리 (카페24 "회원 탈퇴 관리" 참고): 조회만 해요. 탈퇴 처리는 고객이 직접(유예 기간 안 철회 가능)
export default function AdminWithdrawalsPage() {
  const [status, setStatus] = useState('ALL')
  const [reasonType, setReasonType] = useState('')
  const [from, setFrom] = useState(() => monthsAgo(3))
  const [to, setTo] = useState(() => ymd(new Date()))
  const [rows, setRows] = useState<WithdrawalRow[] | null>(null)
  const [err, setErr] = useState<string | null>(null)
  useEffect(() => {
    let alive = true
    fetchWithdrawals({ status, reasonType, from, to }).then((r) => { if (alive) { setRows(r); setErr(null) } },
      (e) => { if (alive) setErr(e instanceof ApiError ? e.problems.join(' / ') : '불러오지 못했어요') })
    return () => { alive = false }
  }, [status, reasonType, from, to])

  return (
    <section>
      <h1 className="admin-title">탈퇴 회원</h1>
      <div className="inventory-bar">
        <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="상태">
          <option value="ALL">모든 상태</option>{Object.entries(WITHDRAWAL_STATUS).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
        </select>
        <select value={reasonType} onChange={(e) => setReasonType(e.target.value)} aria-label="탈퇴 사유">
          <option value="">모든 사유</option>{Object.entries(WITHDRAW_REASON).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
        </select>
        <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} aria-label="시작일" /> ~
        <input type="date" value={to} onChange={(e) => setTo(e.target.value)} aria-label="끝일" />
      </div>
      {err && <p className="form-error">{err}</p>}
      {rows && <p className="admin-muted">검색 결과 {rows.length}건 (최대 500건)</p>}
      {rows && rows.length > 0 && (
        <div className="table-wrap">
          <table className="admin-table">
            <thead><tr><th>회원</th><th>신청일</th><th>상태</th><th>유예 끝</th><th>재가입 제한 끝</th><th>사유</th><th>남긴 말</th></tr></thead>
            <tbody>
              {rows.map((w) => (
                <tr key={w.withdrawalId}>
                  <td>{w.name ?? '(파기됨)'} #{w.memberId}</td><td>{shortDt(w.requestedAt)}</td><td>{WITHDRAWAL_STATUS[w.status] ?? w.status}</td>
                  <td>{w.graceEndAt && shortDt(w.graceEndAt)}</td><td>{w.rejoinCheckEndAt?.slice(0, 10)}</td><td>{w.reasonType}</td><td>{w.reason}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="admin-muted">탈퇴 회원의 개인정보는 보관 기간이 지나면 파기돼요. 주문·결제 기록은 전자상거래법 보관 기간(5년 등) 동안 남아요(검증 필요).</p>
    </section>
  )
}
