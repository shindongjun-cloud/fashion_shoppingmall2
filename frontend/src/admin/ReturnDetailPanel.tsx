import { useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router'
import { ApiError } from '../api/auth'
import {
  CLAIM_ITEM_STATUS, CLAIM_STATUS, CONFIRM_REASONS, GRADE_LABEL, INSPECTION_LABEL, INSPECTION_RESULTS, PICKUP_STATUS,
  adminWithdraw, attachmentUrl, fetchReturnDetail, inspectItem, judgeItem, markArrived, markPickedUp, pickupFailed, processClaim,
  registerPickup, sendBack, type ReturnDetail, type ReturnItem,
} from '../api/claim'
import { REFUND_STATUS_LABEL } from '../api/order'
import { proposeAdditionalRefund } from '../api/adminOrder'
import { ReasonDialog } from './orderUi'
import { shortDt, won, ymd } from './orderQuery'

/**
 * 반품·교환 1건 처리 패널. 왼쪽부터 회수 → 물건별 검수·판정 → 환불/교환 출고·반송.
 * 버튼은 지금 단계에서 할 수 있는 것만 보여요(서버가 다시 확인해요).
 */
export default function ReturnDetailPanel({ claimNo, canJudge, onChanged }: { claimNo: string; canJudge: boolean; onChanged: () => void }) {
  const [d, setD] = useState<ReturnDetail | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [note, setNote] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [dialog, setDialog] = useState<'fail' | 'withdraw' | null>(null)
  const [tracking, setTracking] = useState('')
  const [today] = useState(() => ymd(new Date()))   // 이의 기한 비교용 (한국 날짜)

  const load = useCallback(() => {
    fetchReturnDetail(claimNo).then((x) => { setD(x); setError(null) }, (e) => setError(e instanceof ApiError ? e.problems : ['불러오지 못했어요']))
  }, [claimNo])
  useEffect(load, [load])

  const run = async (work: () => Promise<unknown>, done: string | ((r: unknown) => string)) => {
    setBusy(true)
    setNote(null)
    try {
      const r = await work()
      setNote({ ok: true, text: typeof done === 'string' ? done : done(r) })
      setDialog(null)
      load()
      onChanged()
    } catch (e) {
      setNote({ ok: false, text: (e instanceof ApiError ? e.problems : ['처리하지 못했어요']).join(' ') })
    } finally {
      setBusy(false)
    }
  }

  if (error) return <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>
  if (!d) return <p className="admin-muted">불러오는 중…</p>

  const ps = d.pickupStatus ?? ''
  const finished = d.claimStatus === 'COMPLETED' || d.claimStatus === 'WITHDRAWN'
  const approvedOpen = d.items.some((i) => i.status === 'APPROVED')
  const rejectedOpen = d.items.some((i) => i.status === 'REJECTED') && !d.bounceShipmentNo
  const canWithdraw = !finished && d.items.some((i) => ['RECEIVED', 'PICKUP_WAIT', 'CUSTOMER_CONFIRM_WAIT', 'NOT_ARRIVED'].includes(i.status)) && !d.pickedUpAt

  return (
    <div className="work-panel">
      {note && <p className={`work-note ${note.ok ? 'ok' : 'bad'}`}>{note.text}</p>}
      {dialog === 'fail' && <ReasonDialog title="수거 실패" help="부재·상자 없음 등. 다시 송장을 넣어 재접수할 수 있어요." busy={busy}
        onCancel={() => setDialog(null)} onSubmit={(r) => void run(() => pickupFailed(claimNo, r), '수거 실패로 바꿨어요')} />}
      {dialog === 'withdraw' && <ReasonDialog title="관리자 철회" help="수거 전 물건만 철회돼요. 교환 예약 재고는 풀려요." busy={busy}
        onCancel={() => setDialog(null)} onSubmit={(r) => void run(() => adminWithdraw(claimNo, r), '철회했어요')} />}

      <div className="work-grid">
        {/* 1. 신청 · 회수 */}
        <div className="work-step">
          <h3>신청 · 회수 <small>{CLAIM_STATUS[d.claimStatus] ?? d.claimStatus}</small></h3>
          <p>주문 <span className="mono">{d.orderNo}</span> · {d.ordererName} · {shortDt(d.requestedAt)} 신청</p>
          {d.detail && <p className="admin-muted">고객 내용: {d.detail}</p>}
          <p>회수 <span className="mono">{d.returnShipmentNo}</span> · <b>{PICKUP_STATUS[ps] ?? ps}</b>
            {d.trackingNo && <> · 송장 <span className="mono">{d.trackingNo}</span></>}</p>
          <p className="admin-muted">수거 희망 {d.pickupRequestedDate ?? '-'} · {placeLabel(d.pickupPlace)} · {d.pickupAddress}</p>
          {d.pickupFailCount > 0 && <p className="form-error">수거 실패 {d.pickupFailCount}번: {d.lastPickupFailReason}</p>}
          {!finished && ['WAITING', 'FAILED', 'REGISTERED'].includes(ps) && (
            <div className="scan-form">
              <input value={tracking} onChange={(e) => setTracking(e.target.value)} placeholder={ps === 'REGISTERED' ? '송장 고치기' : '회수 송장번호'} />
              <button type="button" className="btn-dark" disabled={busy || !tracking.trim()}
                onClick={() => void run(() => registerPickup(claimNo, tracking.trim()), '회수 접수했어요. 고객에게 수거 안내를 보냈어요')}>회수 접수</button>
            </div>
          )}
          <div className="reason-dialog-actions">
            {ps === 'REGISTERED' && <>
              <button type="button" className="btn-dark" disabled={busy} onClick={() => void run(() => markPickedUp(claimNo), '수거 완료. 이제 고객은 철회할 수 없어요')}>수거 완료</button>
              <button type="button" className="btn-sub" disabled={busy} onClick={() => setDialog('fail')}>수거 실패</button>
            </>}
            {(ps === 'PICKED_UP' || ps === 'IN_TRANSIT') && (
              <button type="button" className="btn-dark" disabled={busy}
                onClick={() => void run(() => markArrived(claimNo), '도착 처리했어요. 검수 대기 재고로 들어갔어요')}>센터 도착</button>
            )}
            {canWithdraw && canJudge && <button type="button" className="btn-sub" disabled={busy} onClick={() => setDialog('withdraw')}>철회</button>}
          </div>
          {d.returnReceiptNo && <p className="admin-muted">반품 입고 <span className="mono">{d.returnReceiptNo}</span> · {d.arrivedAt && shortDt(d.arrivedAt)} 도착</p>}
          {d.attachments.length > 0 && (
            <div className="claim-photos">
              {d.attachments.map((a) => (
                <a key={a.seq} href={attachmentUrl(claimNo, a.seq)} target="_blank" rel="noreferrer" title={a.fileName ?? ''}>
                  <img src={attachmentUrl(claimNo, a.seq)} alt={a.type === 'INSPECTION' ? '검수 사진' : '고객 증빙 사진'} className="claim-photo" />
                  <small>{a.type === 'INSPECTION' ? '검수' : '고객'}</small>
                </a>
              ))}
            </div>
          )}
        </div>

        {/* 2. 물건별 검수 · 판정 */}
        <div className="work-step">
          <h3>검수 · 판정 <small>물건마다</small></h3>
          {d.items.map((it) => <ItemBox key={it.seq} claimNo={claimNo} it={it} canJudge={canJudge} busy={busy} run={run} />)}
        </div>

        {/* 3. 처리 */}
        <div className="work-step">
          <h3>처리</h3>
          {d.preview && (
            <div>
              <p><b>환불 예정 {won(d.preview.total)}</b></p>
              <table className="pick-table"><tbody>
                {d.preview.lines.map((l, i) => <tr key={i}><td>{l.label}</td><td className="num">{won(l.amount)}</td></tr>)}
              </tbody></table>
            </div>
          )}
          {approvedOpen && canJudge && (
            <button type="button" className="btn-dark" disabled={busy}
              onClick={() => {
                if (window.confirm(d.preview ? `${won(d.preview.total)}을 결제 수단으로 환불할까요?` : '교환품 출고를 지시할까요?')) {
                  void run(() => processClaim(claimNo), (r) => (r as { message: string }).message)
                }
              }}>
              {d.preview ? '환불 실행' : '교환품 출고 지시'}
            </button>
          )}
          {d.exchangeShipmentNo && <p>교환 출고 <span className="mono">{d.exchangeShipmentNo}</span> · <Link to={`/admin/orders/waiting?keyword=${d.orderNo}`}>배송 대기에서 처리</Link></p>}
          {rejectedOpen && canJudge && (
            <>
              <p className="admin-muted">거절한 물건은 이의 기한({d.objectionDue ?? '-'})이 지나면 회사 부담으로 돌려보내요.</p>
              <button type="button" className="btn-sub" disabled={busy || !d.objectionDue || d.objectionDue >= today}
                onClick={() => void run(() => sendBack(claimNo), (r) => `반송 출고 ${(r as { shipmentNo: string }).shipmentNo}를 만들었어요. 배송 대기에서 처리해 주세요`)}>
                반송 출고 만들기
              </button>
            </>
          )}
          {d.bounceShipmentNo && <p>반송 출고 <span className="mono">{d.bounceShipmentNo}</span> · <Link to={`/admin/orders/waiting?keyword=${d.orderNo}`}>배송 대기</Link></p>}
          {d.refunds.map((r) => (
            <div key={r.refundNo} className="refund-box">
              <p>환불 <span className="mono">{r.refundNo}</span> · {REFUND_STATUS_LABEL[r.status] ?? r.status} · <b>{won(r.total)}</b>
                {r.completedAt && <small className="admin-muted"> · {shortDt(r.completedAt)}</small>}</p>
              <table className="pick-table"><tbody>
                {r.lines.map((l, i) => <tr key={i}><td>{l.label}</td><td className="num">{won(l.amount)}</td></tr>)}
              </tbody></table>
            </div>
          ))}
          {d.refunds.length === 0 && !d.preview && !approvedOpen && !rejectedOpen && <p className="admin-muted">{finished ? '끝난 클레임이에요.' : '판정이 끝나면 여기서 처리해요.'}</p>}
        </div>
      </div>

      <details className="claim-history">
        <summary>처리 이력 {d.history.length}건</summary>
        <table className="pick-table"><tbody>
          {d.history.map((h, i) => (
            <tr key={i}>
              <td className="mono">{shortDt(h.at)}</td>
              <td>{h.claimItemSeq ? `상품 ${h.claimItemSeq}` : '클레임'}</td>
              <td>{h.target === 'JUDGMENT_CHANGE' ? `판정 변경: ${h.beforeReason ?? '-'} → ${h.afterReason ?? '-'}`
                : `${label(h.before)} → ${label(h.after)}`}</td>
              <td>{h.reason}</td>
              <td>{h.by}</td>
            </tr>
          ))}
        </tbody></table>
      </details>
    </div>
  )
}

const label = (s: string | null) => (s ? CLAIM_ITEM_STATUS[s] ?? CLAIM_STATUS[s] ?? s : '-')
const placeLabel = (p: string | null) => ({ DOOR: '문 앞', SECURITY: '경비실', HAND_OVER: '직접 전달' } as Record<string, string>)[p ?? ''] ?? p ?? '-'

function ItemBox({ claimNo, it, canJudge, busy, run }: {
  claimNo: string
  it: ReturnItem
  canJudge: boolean
  busy: boolean
  run: (work: () => Promise<unknown>, done: string) => Promise<void>
}) {
  const [result, setResult] = useState('RESELLABLE')
  const [memo, setMemo] = useState('')
  const [photo, setPhoto] = useState<File | null>(null)
  const [reason, setReason] = useState('')
  const [judgeMemo, setJudgeMemo] = useState('')
  const [addReason, setAddReason] = useState('DEFECT')
  const [addMemo, setAddMemo] = useState('')
  // 판정 변경 추가 환불(RF-120): 고객 사유로 환불을 마친 반품만
  const canAdditional = canJudge && it.status === 'REFUNDED' && it.action === 'RETURN' && !it.sellerFault
  const canInspect = it.status === 'ARRIVED'
  const canDecide = canJudge && (it.status === 'INSPECTING' || it.status === 'ARRIVED')
  const canReopen = canJudge && it.status === 'REJECTED'

  return (
    <div className="claim-item-box">
      <p><b>{it.seq}. {it.productName}</b> <small className="admin-muted">{it.option} · {won(it.paymentAmount)}</small></p>
      <p>
        <span className="ship-status">{it.action === 'EXCHANGE' ? '교환' : '반품'}</span>{' '}
        <span className="ship-status">{CLAIM_ITEM_STATUS[it.status] ?? it.status}</span>{' '}
        {it.exchangeOption && <small>→ {it.exchangeOption}{it.freeExchange && ' (무료 교환)'}</small>}
      </p>
      <p className="admin-muted">신청 사유: {it.requestReason}{it.confirmedReason && it.confirmedReason !== it.requestReason && <> · 확정: <b>{it.confirmedReason}</b></>}
        {' '}({it.sellerFault ? '판매자' : '고객'} 사유)</p>
      {it.inspectionResult && <p>검수: {INSPECTION_LABEL[it.inspectionResult] ?? it.inspectionResult}{it.grade && ` → ${GRADE_LABEL[it.grade] ?? it.grade} 재고`}
        {it.inspectionMemo && <small className="admin-muted"> · {it.inspectionMemo}</small>}</p>}
      {it.judgment && <p className="admin-muted">판정 {it.judgment === 'APPROVED' ? '승인' : '거절'} · {it.judgedBy} · {it.judgedAt && shortDt(it.judgedAt)}</p>}
      {it.refundDueDate && <p className="admin-muted">환급 기한 {it.refundDueDate}</p>}

      {canInspect && (
        <div className="pack-form">
          <label>검수 결과 <select value={result} onChange={(e) => setResult(e.target.value)}>
            {INSPECTION_RESULTS.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select></label>
          <input value={memo} onChange={(e) => setMemo(e.target.value)} placeholder="검수 메모 (하자·훼손이면 필수)" maxLength={1000} />
          <input type="file" accept="image/jpeg,image/png,image/webp" onChange={(e) => setPhoto(e.target.files?.[0] ?? null)} />
          <button type="button" className="btn-dark" disabled={busy}
            onClick={() => void run(() => inspectItem(claimNo, it.seq, result, memo.trim(), photo), '검수를 저장했어요')}>검수 저장</button>
        </div>
      )}
      {(canDecide || canReopen) && (
        <div className="pack-form">
          <label>확정 사유 <select value={reason} onChange={(e) => setReason(e.target.value)}>
            {CONFIRM_REASONS.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select></label>
          <input value={judgeMemo} onChange={(e) => setJudgeMemo(e.target.value)} maxLength={500}
            placeholder={canReopen ? '승인으로 바꾸는 이유 (필수)' : '판정 메모 (사유를 바꾸면 필수)'} />
          <div className="reason-dialog-actions">
            <button type="button" className="btn-dark" disabled={busy}
              onClick={() => void run(() => judgeItem(claimNo, it.seq, 'APPROVE', reason, judgeMemo.trim()), '승인했어요. 처리 칸에서 환불·교환 출고를 해 주세요')}>
              {canReopen ? '승인으로 변경' : '승인'}
            </button>
            {canDecide && <button type="button" className="btn-sub" disabled={busy}
              onClick={() => { if (window.confirm('거절할까요? 고객에게 거절 안내가 가고, 7일 이의 기간 뒤 반송해요.')) void run(() => judgeItem(claimNo, it.seq, 'REJECT', reason, judgeMemo.trim()), '거절했어요. 고객에게 안내를 보냈어요') }}>거절</button>}
          </div>
        </div>
      )}
      {canAdditional && (
        <div className="pack-form">
          <label>판매자 사유로 변경 <select value={addReason} onChange={(e) => setAddReason(e.target.value)}>
            {CONFIRM_REASONS.filter((o) => o.label.includes('(판매자)')).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select></label>
          <input value={addMemo} onChange={(e) => setAddMemo(e.target.value)} maxLength={500} placeholder="바꾸는 이유 (이의 인용 내용, 필수)" />
          <button type="button" className="btn-sub" disabled={busy || !addMemo.trim()}
            onClick={() => void run(() => proposeAdditionalRefund(claimNo, it.seq, addReason, null, addMemo.trim()),
              '추가 환불(뺀 배송비)을 제안했어요. 다른 관리자가 환불 관리 > 계좌 송금 처리에서 승인해요')}>추가 환불 제안</button>
        </div>
      )}
    </div>
  )
}
