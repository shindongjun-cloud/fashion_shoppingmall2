import { useState } from 'react'
import { Link } from 'react-router'
import { ApiError } from '../api/auth'
import { CANCEL_REASONS, cancelPayment, type CancelResult } from '../api/adminOrder'
import { won } from './orderQuery'

/**
 * 결제 전액 취소(출고 전). 결제 후 취소 클레임(자동 승인) → 환불 → 토스 취소 → 주문 상품 취소 → 재고 예약 해제.
 * 출고가 있으면(출고 지시~포장 완료) 출고를 먼저 취소해요. 집하된 주문은 반품으로 처리해요.
 */
export function PaymentCancelDialog({ orderNo, amount, onClose, onDone }: {
  orderNo: string
  amount?: number
  onClose: () => void
  onDone: () => void
}) {
  const [code, setCode] = useState(CANCEL_REASONS[0].value)
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string[] | null>(null)
  const [result, setResult] = useState<CancelResult | null>(null)

  const submit = async () => {
    setBusy(true)
    setError(null)
    try {
      const r = await cancelPayment(orderNo, code, reason.trim())
      setResult(r)
      onDone()
    } catch (e) {
      setError(e instanceof ApiError ? e.problems : ['취소하지 못했어요'])
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="reason-dialog" role="dialog" aria-label="결제 전액 취소">
      <strong>결제 전액 취소 · <span className="mono">{orderNo}</span>{amount !== undefined && ` · ${won(amount)}`}</strong>
      {result ? (
        <>
          {result.result === 'DONE' && <p>취소했어요. {won(result.amount)}을 결제 수단으로 환불했어요 (클레임 {result.claimNo}, 환불 {result.refundNo}). <Link to={`/admin/claims?keyword=${encodeURIComponent(result.claimNo ?? '')}`}>취소·환불에서 보기</Link></p>}
          {result.result !== 'DONE' && (
            <p className="form-error">
              {result.result === 'UNKNOWN' ? '토스 응답이 없어 결과를 모르는 상태예요.' : `토스가 거절했어요: ${result.message ?? ''}`}
              {' '}<Link to="/admin/payments">결제 확인</Link> 화면에서 다시 보내 주세요.
            </p>
          )}
          <div className="reason-dialog-actions"><button type="button" className="btn-sub" onClick={onClose}>닫기</button></div>
        </>
      ) : (
        <>
          <p className="admin-muted">출고 전 주문만 돼요. 출고 지시·포장 중이면 출고를 먼저 취소해요. 쿠폰·적립금을 쓴 주문과 일부 취소는 아직 안 돼요.
            결제 수단으로 전액 환불하고, 주문 상품은 "취소", 고객 화면은 "결제 취소(환불)"로 보여요.</p>
          <label>취소 사유 <select value={code} onChange={(e) => setCode(e.target.value)}>
            {CANCEL_REASONS.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}
          </select></label>
          <textarea value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} placeholder="상세 사유 (필수, 예: 고객 전화 - 사이즈 잘못 고름)" autoFocus />
          {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
          <div className="reason-dialog-actions">
            <button type="button" className="btn-dark" disabled={busy || !reason.trim()}
              onClick={() => { if (window.confirm('결제를 전액 취소하고 환불할까요? 되돌릴 수 없어요.')) void submit() }}>전액 취소</button>
            <button type="button" className="btn-sub" onClick={onClose}>닫기</button>
          </div>
        </>
      )}
    </div>
  )
}
