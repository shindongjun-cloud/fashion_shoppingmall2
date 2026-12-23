import { useCallback, useEffect, useState } from 'react'
import { can as hasPermission } from '../api/admin'
import { ApiError } from '../api/auth'
import { convertToTransfer, fetchPaymentIssues, fetchReconcile, recheckPayment, retryCancel, runReconcile, type PaymentIssues, type ReconcileStatus } from '../api/adminOrder'
import { CANCEL_ROLES } from '../api/adminOrder'
import { shortDt, won } from './orderQuery'
import { useAdmin } from './useAdmin'

const CANCEL_STATUS: Record<string, string> = { UNKNOWN: '응답 없음(결과 모름)', FAILED: '실패', REQUESTED: '보내는 중' }

// 결제 확인: 토스 응답이 없어 결과를 모르는 결제, 실패·응답 없음인 결제 취소. 정기 작업(대사)도 다시 확인하지만 관리자가 바로 누를 수 있어요
export default function AdminPaymentIssuesPage() {
  const { me } = useAdmin()
  const can = hasPermission(me, CANCEL_ROLES)
  const [data, setData] = useState<PaymentIssues | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [rec, setRec] = useState<ReconcileStatus | null>(null)
  const [convertWhy, setConvertWhy] = useState<Record<string, string>>({})

  const load = useCallback(() => {
    fetchPaymentIssues().then(setData, (e) => setError(e instanceof ApiError ? e.problems : ['불러오지 못했어요']))
    fetchReconcile().then(setRec, () => setRec(null))
  }, [])
  useEffect(() => { load() }, [load])

  const run = async (fn: () => Promise<string>) => {
    setBusy(true)
    setError(null)
    setNotice(null)
    try { setNotice(await fn()) } catch (e) { setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요']) } finally { setBusy(false); load() }
  }

  return (
    <section className="pay-issue">
      <h1 className="admin-title">결제 확인</h1>
      <p className="admin-muted">토스에 다시 물어봐서 결과를 맞춰요. 같은 요청 키로 보내서 두 번 결제·두 번 취소되지 않아요.
        {!can && ' 처리는 최고 관리자·고객센터만 할 수 있어요.'}</p>
      {notice && <p className="welcome">{notice}</p>}
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}

      <h2>결제 확인 필요 {data && <b>{data.payments.length}</b>}</h2>
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>주문번호</th><th>주문자</th><th className="num">금액</th><th>결과 모름 시작</th><th>마지막 확인</th><th /></tr></thead>
          <tbody>
            {data && data.payments.length === 0 && <tr><td colSpan={6} className="admin-empty">확인할 결제가 없어요.</td></tr>}
            {data?.payments.map((p) => (
              <tr key={p.pgOrderNo}>
                <td className="mono">{p.orderNo}<br /><small className="admin-muted">{p.pgOrderNo}</small></td>
                <td>{p.ordererName}</td>
                <td className="num">{won(p.amount)}</td>
                <td>{p.since ? shortDt(p.since) : '-'}</td>
                <td>{p.lastCheckedAt ? shortDt(p.lastCheckedAt) : '-'}</td>
                <td><button type="button" className="btn-sub" disabled={!can || busy}
                  onClick={() => void run(async () => `결제 상태: ${(await recheckPayment(p.pgOrderNo)).status}`)}>다시 확인</button></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <h2>결제 취소 확인 필요 {data && <b>{data.cancels.length}</b>}</h2>
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>주문번호</th><th>상태</th><th className="num">금액</th><th>사유</th><th>실패 내용</th><th>요청</th><th /></tr></thead>
          <tbody>
            {data && data.cancels.length === 0 && <tr><td colSpan={7} className="admin-empty">확인할 결제 취소가 없어요.</td></tr>}
            {data?.cancels.map((c) => (
              <tr key={`${c.paymentId}-${c.cancelSeq}`}>
                <td className="mono">{c.orderNo}{c.refundNo && <><br /><small className="admin-muted">{c.refundNo}</small></>}</td>
                <td><span className="issue-badge">{CANCEL_STATUS[c.status] ?? c.status}</span>{c.retryCount > 0 && <><br /><small className="admin-muted">다시 시도 {c.retryCount}번</small></>}</td>
                <td className="num">{won(c.amount)}</td>
                <td>{c.reason}</td>
                <td>{c.failCode && <small className="mono">{c.failCode}</small>}{c.failMessage && <><br /><small className="admin-muted">{c.failMessage}</small></>}</td>
                <td>{shortDt(c.requestedAt)}</td>
                <td>{c.status !== 'REQUESTED' && (
                  <button type="button" className="btn-sub" disabled={!can || busy}
                    onClick={() => void run(async () => {
                      const r = await retryCancel(c.paymentId, c.cancelSeq)
                      return r.result === 'DONE' ? `취소했어요 (${won(r.amount)} 환불)` : `아직 안 됐어요: ${r.result} ${r.message ?? ''}`
                    })}>다시 보내기</button>
                )}
                {c.status === 'FAILED' && c.refundStatus === 'FAILED' && c.refundNo && (() => {
                  const no = c.refundNo
                  return (
                    <span className="refund-work-exec">
                      <input aria-label="직접 송금 전환 사유" placeholder="전환 사유" value={convertWhy[no] ?? ''}
                        onChange={(e) => setConvertWhy({ ...convertWhy, [no]: e.target.value })} />
                      <button type="button" className="btn-sub small" disabled={!can || busy || !(convertWhy[no] ?? '').trim()}
                        onClick={() => void run(async () => (await convertToTransfer(no, convertWhy[no] ?? '')).message)}>직접 송금으로</button>
                    </span>
                  )
                })()}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <h2>매일 대사 {rec?.last && <b>{rec.last.diffs.length}</b>}</h2>
      <p className="admin-muted">매일 아침 6시 30분에 최근 3일 결제를 토스와 비교해요(토스 잔액 = 취소 가능 금액 + 직접 송금 합). 결과를 모르던 결제는 토스 답으로 바로 맞추고,
        돈이 다른 결제는 자동으로 바꾸지 않고 주문 메모(처리 필요)와 최고 관리자 메일로 알려요.
        {rec && <> 토스 알림(웹훅): 오늘 {rec.webhooksToday}건 · 재시도 대기 {rec.webhooksWaiting}건 · 실패 {rec.webhooksFailed}건.</>}</p>
      {rec?.last
        ? <p className="admin-muted">마지막 대사 {shortDt(rec.last.finishedAt)} · {rec.last.checked}건 비교 · 바로 맞춤 {rec.last.fixed}건 · 토스 응답 없음 {rec.last.noResponse}건</p>
        : <p className="admin-muted">서버를 켠 뒤 아직 대사를 돌리지 않았어요.</p>}
      <button type="button" className="btn-sub small" disabled={!can || busy}
        onClick={() => void run(async () => { const r = await runReconcile(); return `대사를 돌렸어요: ${r.checked}건 비교, 차이 ${r.diffs.length}건` })}>지금 대사</button>
      {rec?.last && rec.last.diffs.length > 0 && (
        <div className="admin-table-wrap">
          <table className="admin-table order-table">
            <thead><tr><th>주문번호</th><th>우리 / 토스</th><th>내용</th></tr></thead>
            <tbody>
              {rec.last.diffs.map((d) => (
                <tr key={`${d.paymentId}-${d.kind}`}>
                  <td className="mono" data-label="주문번호">{d.orderNo ?? '-'}<br /><small className="admin-muted">{d.pgOrderNo}</small></td>
                  <td data-label="상태">{d.ourStatus ?? '-'} / {d.pgStatus ?? '-'}</td>
                  <td data-label="내용">{d.note}{!d.fresh && <small className="admin-muted"> (전에 찾은 차이)</small>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}
