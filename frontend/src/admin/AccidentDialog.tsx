import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { ApiError } from '../api/auth'
import { BOUNCE_REASONS, fetchAccident, markBounced, markLost, refundLost, resendLost, type Accident } from '../api/adminOrder'

const won = (n: number) => `${n.toLocaleString('ko-KR')}원`

type Mode = 'LOST' | 'BOUNCE' | 'RESEND' | 'REFUND'

/**
 * 배송 사고 처리 (DeliveryAccidentService):
 * 배송 중 → [분실 확정] / [반송 확정], 분실 → [재발송](재고 있을 때) / [분실 환불], 반송 → 반품 관리 화면에서 도착·귀책·환불
 */
export default function AccidentDialog({ deliveryNo, onClose, onDone }: { deliveryNo: string; onClose: () => void; onDone: (message: string) => void }) {
  const [info, setInfo] = useState<Accident | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [mode, setMode] = useState<Mode | null>(null)
  const [reason, setReason] = useState('')
  const [bounceReason, setBounceReason] = useState('')
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    let alive = true
    fetchAccident(deliveryNo).then(
      (d) => { if (alive) setInfo(d) },
      (e) => { if (alive) setError(e instanceof ApiError ? e.problems : ['배송 정보를 불러오지 못했어요']) },
    )
    return () => { alive = false }
  }, [deliveryNo])

  const run = async () => {
    if (!mode) return
    setBusy(true)
    setError(null)
    try {
      const why = reason.trim()
      if (mode === 'LOST') {
        await markLost(deliveryNo, why)
        onDone(`${deliveryNo} 분실 확정했어요. [분실·반송] 탭에서 재발송 또는 분실 환불을 골라 주세요`)
      } else if (mode === 'BOUNCE') {
        const r = await markBounced(deliveryNo, bounceReason, why)
        onDone(`${deliveryNo} 반송 확정했어요. 반품 관리에서 클레임 ${r.claimNo} 도착 → 귀책 확정 → 환불을 해 주세요`)
      } else if (mode === 'RESEND') {
        const r = await resendLost(deliveryNo, why)
        onDone(`재발송 출고 ${r.shipmentNo}를 만들었어요. 배송 대기 화면에서 피킹·포장·송장·배송중 처리를 해 주세요`)
      } else {
        const r = await refundLost(deliveryNo, why)
        onDone(`분실 환불 ${r.claimNo}: ${r.result === 'DONE' ? `${won(r.amount)} 환불했어요` : r.message}`)
      }
    } catch (e) {
      setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요'])
    } finally {
      setBusy(false)
    }
  }

  const st = info?.status
  const inDelivery = st === 'PICKED_UP' || st === 'IN_TRANSIT' || st === 'OUT_FOR_DELIVERY'
  const canAccident = info && (info.deliveryType === 'NORMAL' || info.deliveryType === 'RESEND')
  const noStock = info?.pendingLost.some((i) => i.freeStock < 1) ?? false
  const lostTotal = info?.pendingLost.reduce((s, i) => s + i.paymentAmount, 0) ?? 0
  const needReason = mode !== 'BOUNCE'
  const ready = mode && (!needReason || reason.trim()) && (mode !== 'BOUNCE' || bounceReason)

  return (
    <div className="reason-dialog accident-dialog" role="dialog" aria-label="배송 사고 처리">
      <strong>배송 사고 처리 ({deliveryNo})</strong>
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      {!info && !error && <p className="admin-muted">불러오는 중…</p>}

      {info && !canAccident && <p className="admin-muted">교환·반송 출고는 여기서 처리하지 않아요(반품·교환 관리 화면).</p>}

      {info && canAccident && inDelivery && (
        <>
          <p className="admin-muted">택배사에서 분실·반송을 확인했을 때만 해요. 확정하면 되돌릴 수 없어요.</p>
          <div className="accident-modes">
            <label><input type="radio" name="acc" checked={mode === 'LOST'} disabled={st === 'OUT_FOR_DELIVERY'} onChange={() => setMode('LOST')} />
              분실 확정 {st === 'OUT_FOR_DELIVERY' && <small className="admin-muted">(배송 출발 뒤는 택배사에 먼저 확인)</small>}</label>
            <label><input type="radio" name="acc" checked={mode === 'BOUNCE'} onChange={() => setMode('BOUNCE')} /> 반송 확정(물건이 돌아와요)</label>
          </div>
          {mode === 'BOUNCE' && (
            <>
              <label>반송 사유 <select value={bounceReason} onChange={(e) => setBounceReason(e.target.value)}>
                <option value="">골라 주세요</option>
                {BOUNCE_REASONS.map((b) => <option key={b.value} value={b.value}>{b.label}</option>)}
              </select></label>
              <p className="admin-muted">귀책은 물건이 도착한 뒤 반품 관리 화면에서 정해요. 고객 사유면 편도 배송비 3,000원을 빼고, 택배사·판매자 사유면 배송비까지 전액 돌려줘요.</p>
            </>
          )}
        </>
      )}

      {info && st === 'LOST' && (
        <>
          {info.pendingLost.length === 0 ? (
            <p className="admin-muted">
              처리를 마쳤어요.
              {info.resendShipmentNo && <> 재발송 출고 <span className="mono">{info.resendShipmentNo}</span>.</>}
              {info.refundClaimNo && <> 분실 환불 클레임 <span className="mono">{info.refundClaimNo}</span>.</>}
            </p>
          ) : (
            <>
              <table className="admin-table compact">
                <thead><tr><th>분실 상품</th><th>옵션</th><th className="num">결제 금액</th><th className="num">남은 재고</th></tr></thead>
                <tbody>
                  {info.pendingLost.map((i) => (
                    <tr key={i.orderItemSeq} className={i.freeStock < 1 ? 'row-warn' : ''}>
                      <td>{i.productName}</td><td>{i.option}</td><td className="num">{won(i.paymentAmount)}</td><td className="num">{i.freeStock}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              <div className="accident-modes">
                <label><input type="radio" name="acc" checked={mode === 'RESEND'} disabled={noStock} onChange={() => setMode('RESEND')} />
                  재발송 {noStock && <small className="admin-muted">(재고 없는 상품이 있어요)</small>}</label>
                <label><input type="radio" name="acc" checked={mode === 'REFUND'} onChange={() => setMode('REFUND')} />
                  분실 환불 (상품 {won(lostTotal)}, 남는 상품이 없으면 배송비도. 차감 없음)</label>
              </div>
            </>
          )}
        </>
      )}

      {info && st === 'BOUNCED' && (
        <p className="admin-muted">
          반송 처리 중이에요. 반품 관리에서 도착 → 검수 → 귀책 확정 → 환불을 해 주세요.
          {info.bounceClaimNo && <> <Link to={`/admin/returns?keyword=${encodeURIComponent(info.bounceClaimNo)}`}>클레임 {info.bounceClaimNo} 열기</Link></>}
        </p>
      )}

      {info && canAccident && !inDelivery && st !== 'LOST' && st !== 'BOUNCED' && (
        <p className="admin-muted">배송 중(집하 완료~배송 출발)인 배송만 분실·반송으로 처리해요.</p>
      )}

      {mode && (
        <textarea value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} autoFocus
          placeholder={needReason ? '사유 (필수, 예: 택배사 사고 접수번호 123 분실 확인)' : '내용 (선택, 예: 고객 통화 - 이사 감)'} />
      )}
      <div className="reason-dialog-actions">
        {mode && <button type="button" className="btn-dark" disabled={busy || !ready} onClick={() => void run()}>확인</button>}
        <button type="button" className="btn-sub" onClick={onClose}>닫기</button>
      </div>
    </div>
  )
}
