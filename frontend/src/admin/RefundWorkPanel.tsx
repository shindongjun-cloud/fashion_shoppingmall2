import { useCallback, useEffect, useState } from 'react'
import { can as hasPermission } from '../api/admin'
import { ApiError } from '../api/auth'
import {
  approveAdditionalRefund, approveTransfer, executeTransfer, fetchAdditionalRefunds, fetchTransfers, rejectAdditionalRefund,
  JUDGE_PERMISSION, TRANSFER_APPROVE_ROLES, TRANSFER_ROLES, type AdditionalPending, type TransferRow,
} from '../api/adminOrder'
import { shortDt, won } from './orderQuery'
import { useAdmin } from './useAdmin'

const STATUS: Record<string, string> = { ACCOUNT_WAIT: '계좌 대기', EXECUTE_WAIT: '송금 대기', EXECUTING: '송금 중', COMPLETED: '송금 완료' }
const TYPE: Record<string, string> = { CLAIM_REFUND: '클레임 환불', ADDITIONAL: '추가 환불', DELAY_COMPENSATION: '지연배상금' }

// 계좌 송금 처리 (환불 관리 안의 탭): 토스로 돌려줄 수 없는 환불·지연배상금의 2인 승인·송금 기록, 판정 변경 추가 환불 승인.
// 승인한 사람과 송금 기록하는 사람은 달라야 해요(RF-115). 계좌번호는 가린 값만 보여요
export default function RefundWorkPanel() {
  const { me } = useAdmin()
  const canApprove = hasPermission(me, TRANSFER_APPROVE_ROLES)
  const canExecute = hasPermission(me, TRANSFER_ROLES)
  const canJudge = hasPermission(me, JUDGE_PERMISSION)
  const [rows, setRows] = useState<TransferRow[] | null>(null)
  const [adds, setAdds] = useState<AdditionalPending[] | null>(null)
  const [refs, setRefs] = useState<Record<string, string>>({})
  const [rejects, setRejects] = useState<Record<string, string>>({})
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [busy, setBusy] = useState(false)

  const load = useCallback(() => {
    fetchTransfers().then(setRows, (e) => setError(e instanceof ApiError ? e.problems : ['불러오지 못했어요']))
    fetchAdditionalRefunds().then(setAdds, () => setAdds([]))
  }, [])
  useEffect(() => { load() }, [load])

  const run = async (fn: () => Promise<string>) => {
    setBusy(true)
    setError(null)
    setNotice(null)
    try { setNotice(await fn()) } catch (e) { setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요']) } finally { setBusy(false); load() }
  }

  return (
    <div className="refund-work">
      <p className="admin-muted">토스로 취소할 수 없는 결제(부분 취소 불가·이미 직접 송금한 결제·토스 거절)와 늦어진 환불의 지연배상금은 고객 계좌로 보내요.
        고객이 주문 상세에서 본인 명의 계좌를 넣으면 송금 대기가 되고, 한 사람이 승인하고 <b>다른 사람</b>이 송금한 뒤 이체 번호를 기록해요.
        계좌를 안 주면 7일마다 3번까지 다시 요청하고, 계좌 원문은 송금 30일 뒤 지워요.</p>
      {notice && <p className="welcome">{notice}</p>}
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}

      <h2>계좌 송금 {rows && <b>{rows.filter((r) => r.status !== 'COMPLETED').length}</b>}</h2>
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>환불번호</th><th>구분</th><th className="num">금액</th><th>상태</th><th>계좌</th><th>승인 · 송금</th><th>처리</th></tr></thead>
          <tbody>
            {rows && rows.length === 0 && <tr><td colSpan={7} className="admin-empty">계좌로 보낼 환불이 없어요.</td></tr>}
            {rows?.map((r) => (
              <tr key={r.refundNo}>
                <td className="mono" data-label="환불번호">{r.refundNo}<br /><small className="admin-muted">{r.orderNo}</small></td>
                <td data-label="구분">{TYPE[r.refundType] ?? r.refundType}{r.originalRefundNo && <><br /><small className="admin-muted">원래 {r.originalRefundNo}</small></>}</td>
                <td className="num" data-label="금액">{won(r.amount)}{r.delayDays > 0 && <><br /><small className="admin-muted">{r.delayDays}일 늦음</small></>}</td>
                <td data-label="상태"><span className="issue-badge">{STATUS[r.status] ?? r.status}</span>
                  {r.status === 'ACCOUNT_WAIT' && <><br /><small className="admin-muted">요청 {r.requestCount}번{r.requestedAt && ` · ${shortDt(r.requestedAt)}`}</small></>}</td>
                <td data-label="계좌">{r.accountMasked ? <>{r.bank} <span className="mono">{r.accountMasked}</span>
                  {r.holderResult === 'MISMATCHED' && <><br /><small className="admin-muted">예금주 불일치(고객이 다시 넣어야 해요)</small></>}</> : '-'}</td>
                <td data-label="승인 · 송금">{r.approvedBy ?? '-'} · {r.executedBy ?? '-'}
                  {r.referenceNo && <><br /><small className="mono">{r.referenceNo}</small></>}{r.transferredAt && <><br /><small className="admin-muted">{shortDt(r.transferredAt)}</small></>}</td>
                <td data-label="처리">
                  {r.status === 'EXECUTE_WAIT' && !r.approvedBy && (
                    <button type="button" className="btn-sub small" disabled={!canApprove || busy}
                      onClick={() => void run(async () => (await approveTransfer(r.refundNo)).message)}>승인</button>
                  )}
                  {r.status === 'EXECUTE_WAIT' && r.approvedBy && (
                    <span className="refund-work-exec">
                      <input aria-label="은행 이체 번호" placeholder="이체 번호" value={refs[r.refundNo] ?? ''} maxLength={50}
                        onChange={(e) => setRefs({ ...refs, [r.refundNo]: e.target.value })} />
                      <button type="button" className="btn-sub small" disabled={!canExecute || busy || !(refs[r.refundNo] ?? '').trim()}
                        onClick={() => void run(async () => (await executeTransfer(r.refundNo, refs[r.refundNo] ?? '')).message)}>송금 기록</button>
                    </span>
                  )}
                  {r.status === 'ACCOUNT_WAIT' && <small className="admin-muted">고객 계좌 기다림</small>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <h2>추가 환불 승인 대기 {adds && <b>{adds.length}</b>}</h2>
      <p className="admin-muted">고객 사유로 환불을 마친 반품을 판매자 사유로 바꾸면(반품 관리 상세 → 추가 환불) 처음 환불에서 뺀 배송비를 돌려줘요. 제안한 사람과 다른 사람이 승인해요(RF-79).</p>
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>추가 환불</th><th>클레임</th><th className="num">금액</th><th>제안</th><th>내용</th><th>처리</th></tr></thead>
          <tbody>
            {adds && adds.length === 0 && <tr><td colSpan={6} className="admin-empty">승인할 추가 환불이 없어요.</td></tr>}
            {adds?.map((a) => (
              <tr key={a.refundNo}>
                <td className="mono" data-label="추가 환불">{a.refundNo}<br /><small className="admin-muted">원래 {a.originalRefundNo}</small></td>
                <td className="mono" data-label="클레임">{a.claimNo ?? '-'}<br /><small className="admin-muted">{a.orderNo}</small></td>
                <td className="num" data-label="금액">{won(a.amount)}</td>
                <td data-label="제안">{a.proposedBy ?? '-'}<br /><small className="admin-muted">{shortDt(a.proposedAt)}</small></td>
                <td data-label="내용"><small>{a.reason ?? '-'}</small></td>
                <td data-label="처리">
                  <button type="button" className="btn-sub small" disabled={!canJudge || busy}
                    onClick={() => void run(async () => (await approveAdditionalRefund(a.refundNo)).message ?? "승인했어요")}>승인·환불</button>
                  <span className="refund-work-exec">
                    <input aria-label="반려 사유" placeholder="반려 사유" value={rejects[a.refundNo] ?? ''}
                      onChange={(e) => setRejects({ ...rejects, [a.refundNo]: e.target.value })} />
                    <button type="button" className="btn-sub small" disabled={!canJudge || busy || !(rejects[a.refundNo] ?? '').trim()}
                      onClick={() => void run(async () => (await rejectAdditionalRefund(a.refundNo, rejects[a.refundNo] ?? '')).message)}>반려</button>
                  </span>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  )
}
