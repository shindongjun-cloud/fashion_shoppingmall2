import { useEffect, useMemo, useState } from 'react'
import { ApiError } from '../api/auth'
import {
  CLAIM_ITEM_STATUS, CLAIM_STATUS, PICKUP_PLACES, PICKUP_STATUS, cancelItems, fetchCancelQuote, fetchClaimForm, fetchMyClaims, fetchQuote, requestClaim,
  withdrawClaim, type ClaimForm, type ClaimInfo, type ClaimRequest, type Quote,
} from '../api/claim'
import { formatDateTime } from '../api/order'
import { formatPrice } from '../api/product'

type Mode = 'CANCEL' | 'RETURN' | 'EXCHANGE'

/**
 * 주문 상세 아래: 내 취소·교환·반품 현황 + 신청.
 * - 취소: 상품 준비 전(결제 완료)만, 바로 결제 부분 취소
 * - 반품·교환: 배송 완료 뒤. 고객 사유 7일, 상품 문제는 사진 필수. 교환은 사이즈(같은 색, 1회 무료)·상품 문제만
 */
export default function ClaimSection({ orderNo, onChanged }: { orderNo: string; onChanged: () => void }) {
  const [claims, setClaims] = useState<ClaimInfo[]>([])
  const [form, setForm] = useState<ClaimForm | null>(null)
  const [mode, setMode] = useState<Mode | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)

  const load = () => {
    fetchMyClaims(orderNo).then(setClaims, () => setClaims([]))
    fetchClaimForm(orderNo).then(setForm, () => setForm(null))
  }
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(load, [orderNo])

  const canCancel = !!form?.items.some((i) => i.cancelable)
  const canReturn = !!form?.items.some((i) => i.returnable)
  const done = (text: string) => { setMsg({ ok: true, text }); setMode(null); load(); onChanged() }

  return (
    <div className="my-claims">
      {msg && <p className={msg.ok ? 'welcome' : 'cart-msg warn'}>{msg.text}</p>}
      {claims.length > 0 && <h2>취소·교환·반품</h2>}
      {claims.map((c) => (
        <div key={c.claimNo} className="my-claim">
          <p><b>{c.claimType === 'PAID_CANCEL' ? '취소' : c.lines.some((l) => l.action === 'EXCHANGE') ? '교환' : '반품'}</b>
            {' '}· {CLAIM_STATUS[c.status] ?? c.status} · <span className="mono">{c.claimNo}</span> · {formatDateTime(c.requestedAt)}</p>
          {c.reasonName && <p className="hint small">사유: {c.reasonName}</p>}
          {c.lines.map((l) => (
            <p key={l.seq} className="small">{l.productName} ({l.option}){l.exchangeOption && ` → ${l.exchangeOption}`} · {CLAIM_ITEM_STATUS[l.status] ?? l.status}</p>
          ))}
          {c.pickupStatus && c.pickupStatus !== 'CANCELED' && (
            <p className="hint small">회수: {PICKUP_STATUS[c.pickupStatus] ?? c.pickupStatus}{c.pickupTrackingNo && <> · 송장 <span className="mono">{c.pickupTrackingNo}</span></>}</p>
          )}
          {c.claimType !== 'PAID_CANCEL' && c.quotedRefund > 0 && <p className="hint small">예상 환불 {formatPrice(c.quotedRefund)} (검수 뒤 확정돼요)</p>}
          {c.canWithdraw && (
            <button type="button" className="link-button" disabled={busy} onClick={async () => {
              if (!confirm('신청을 철회할까요? 택배 기사가 가져가기 전까지만 철회할 수 있어요.')) return
              setBusy(true)
              try { await withdrawClaim(c.claimNo); done('신청을 철회했어요') }
              catch (e) { setMsg({ ok: false, text: e instanceof ApiError ? e.message : '철회하지 못했어요' }) }
              finally { setBusy(false) }
            }}>신청 철회</button>
          )}
        </div>
      ))}

      {form && (canCancel || canReturn) && !mode && (
        <div className="row-buttons">
          {canCancel && <button type="button" className="btn-sub" onClick={() => { setMsg(null); setMode('CANCEL') }}>주문 취소</button>}
          {canReturn && <button type="button" className="btn-sub" onClick={() => { setMsg(null); setMode('EXCHANGE') }}>교환 신청</button>}
          {canReturn && <button type="button" className="btn-sub" onClick={() => { setMsg(null); setMode('RETURN') }}>반품 신청</button>}
        </div>
      )}
      {form && !canCancel && !canReturn && form.blockedOrder && <p className="hint small">{form.blockedOrder}</p>}
      {form && mode === 'CANCEL' && <CancelForm form={form} busy={busy} setBusy={setBusy} onClose={() => setMode(null)} onDone={done}
        onError={(t) => setMsg({ ok: false, text: t })} />}
      {form && (mode === 'RETURN' || mode === 'EXCHANGE') && <ReturnForm key={mode} type={mode} form={form} busy={busy} setBusy={setBusy}
        onClose={() => setMode(null)} onDone={done} />}
    </div>
  )
}

function CancelForm({ form, busy, setBusy, onClose, onDone, onError }: {
  form: ClaimForm; busy: boolean; setBusy: (b: boolean) => void; onClose: () => void; onDone: (t: string) => void; onError: (t: string) => void
}) {
  const items = form.items.filter((i) => i.cancelable)
  const [seqs, setSeqs] = useState<number[]>(items.map((i) => i.seq))
  const [reason, setReason] = useState('')
  const [fetched, setFetched] = useState<{ key: string; q: Quote } | null>(null)
  const key = [...seqs].sort().join(',')
  useEffect(() => {
    if (seqs.length === 0) return
    let live = true
    fetchCancelQuote(form.orderNo, seqs).then((q) => { if (live) setFetched({ key, q }) }, () => {})
    return () => { live = false }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [form.orderNo, key])
  const quote = fetched?.key === key ? fetched.q : null
  return (
    <div className="claim-panel">
      <h3>주문 취소</h3>
      <p className="hint small">상품 준비 전인 상품만 바로 취소돼요. 결제 수단으로 환불하고, 남는 상품이 없으면 배송비도 돌려드려요.</p>
      <div className="claim-items">
        {items.map((i) => (
          <label key={i.seq}>
            <input type="checkbox" checked={seqs.includes(i.seq)} onChange={() => setSeqs(seqs.includes(i.seq) ? seqs.filter((s) => s !== i.seq) : [...seqs, i.seq])} />
            {i.productName} ({i.colorName} / {i.sizeName}) · {formatPrice(i.paymentAmount)}
          </label>
        ))}
      </div>
      <label className="claim-field">취소 사유 (선택)<input value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} placeholder="예: 다른 사이즈로 다시 주문할게요" /></label>
      {seqs.length > 0 && quote && (
        <div className="quote-box">
          <table><tbody>
            {quote.lines.map((l, i) => <tr key={i}><td>{l.label}</td><td className="num">{formatPrice(l.amount)}</td></tr>)}
            <tr><td><b>예상 환불</b></td><td className="num"><b>{formatPrice(quote.total)}</b></td></tr>
          </tbody></table>
          {quote.note && <p className="hint small">{quote.note}</p>}
        </div>
      )}
      <div className="row-buttons">
        <button type="button" className="btn-main" disabled={busy || seqs.length === 0} onClick={async () => {
          if (!confirm('선택한 상품을 취소할까요?')) return
          setBusy(true)
          try {
            const r = await cancelItems(form.orderNo, seqs, reason.trim())
            if (r.result === 'DONE') onDone(`${formatPrice(r.amount)}을 환불했어요. 카드사에 따라 반영까지 며칠 걸릴 수 있어요`)
            else onError('취소를 접수했지만 결제사 응답을 기다리고 있어요. 잠시 뒤 다시 확인해 주세요')
          } catch (e) { onError(e instanceof ApiError ? e.message : '취소하지 못했어요') }
          finally { setBusy(false) }
        }}>취소하기</button>
        <button type="button" className="btn-sub" onClick={onClose}>닫기</button>
      </div>
    </div>
  )
}

function ReturnForm({ type, form, busy, setBusy, onClose, onDone }: {
  type: 'RETURN' | 'EXCHANGE'; form: ClaimForm; busy: boolean; setBusy: (b: boolean) => void; onClose: () => void; onDone: (t: string) => void
}) {
  const items = form.items.filter((i) => i.returnable)
  const reasons = form.reasons.filter((r) => type === 'RETURN' || r.exchangeAllowed)
  const [seqs, setSeqs] = useState<number[]>(items.length === 1 ? [items[0].seq] : [])
  const [reasonCode, setReasonCode] = useState('')
  const [exchangeSku, setExchangeSku] = useState<Record<number, number>>({})
  const [detail, setDetail] = useState('')
  const [place, setPlace] = useState('DOOR')
  const [photos, setPhotos] = useState<File[]>([])
  const [fetchedQuote, setQuote] = useState<Quote | null>(null)
  const [error, setError] = useState<string | null>(null)
  const reason = reasons.find((r) => r.code === reasonCode)
  const label = type === 'RETURN' ? '반품' : '교환'

  const req: ClaimRequest = useMemo(() => ({
    type, reasonCode, detail: detail.trim(), pickupPlace: place,
    items: seqs.map((s) => ({ seq: s, exchangeSkuId: type === 'EXCHANGE' ? exchangeSku[s] ?? null : null })),
  }), [type, reasonCode, detail, place, seqs, exchangeSku])
  const ready = seqs.length > 0 && !!reasonCode && (type === 'RETURN' || seqs.every((s) => exchangeSku[s]))
  const reqKey = JSON.stringify({ ...req, detail: '' })
  const quote = ready ? fetchedQuote : null

  // 고를 때마다 예상 금액 (서버가 실제 환불과 같은 규칙으로 계산)
  useEffect(() => {
    if (!ready) return
    let alive = true
    fetchQuote(form.orderNo, JSON.parse(reqKey)).then(
      (q) => { if (alive) { setQuote(q); setError(null) } },
      (e) => { if (alive) { setQuote(null); setError(e instanceof ApiError ? e.message : '계산하지 못했어요') } },
    )
    return () => { alive = false }
  }, [ready, reqKey, form.orderNo])

  return (
    <div className="claim-panel">
      <h3>{label} 신청</h3>
      <p className="hint small">
        {type === 'RETURN'
          ? `단순 변심·사이즈 등 고객 사유는 배송 완료 7일 안에, 반품 배송비 ${formatPrice(form.returnFee)}을 빼고 환불해요. 상품 문제는 배송비 없이 전액 환불해요.`
          : '사이즈 교환은 같은 색상의 다른 사이즈로 한 번 무료예요. 불량·오배송은 원하는 옵션으로 바꿔 드려요. 다른 상품으로 바꾸려면 반품 뒤 다시 주문해 주세요.'}
      </p>
      <div className="claim-items">
        {form.items.map((i) => {
          const on = seqs.includes(i.seq)
          const options = i.exchangeOptions.filter((o) => (reason?.sellerFault || o.sameColor) && !(o.colorName === i.colorName && o.sizeName === i.sizeName))
          return (
            <div key={i.seq}>
              <label className={i.returnable ? '' : 'off'}>
                <input type="checkbox" disabled={!i.returnable} checked={on}
                  onChange={() => setSeqs(on ? seqs.filter((s) => s !== i.seq) : [...seqs, i.seq])} />
                {i.productName} ({i.colorName} / {i.sizeName}) · {formatPrice(i.paymentAmount)}
                {!i.returnable && i.blocked && <small> — {i.blocked}</small>}
                {i.returnable && i.customerDeadline && <small className="hint"> · 고객 사유 {formatDateTime(i.customerDeadline).slice(0, 10)}까지</small>}
              </label>
              {type === 'EXCHANGE' && on && (
                <label className="claim-field">바꿀 옵션
                  <select value={exchangeSku[i.seq] ?? ''} onChange={(e) => setExchangeSku({ ...exchangeSku, [i.seq]: Number(e.target.value) })}>
                    <option value="">고르세요</option>
                    {options.map((o) => <option key={o.skuId} value={o.skuId} disabled={o.available < 1}>{o.colorName} / {o.sizeName}{o.available < 1 ? ' (품절)' : ''}</option>)}
                  </select>
                  {i.freeExchangeUsed && <small className="hint">사이즈 무료 교환을 이미 쓰셨어요. 상품 문제만 교환할 수 있어요.</small>}
                </label>
              )}
            </div>
          )
        })}
      </div>
      <label className="claim-field">사유
        <select value={reasonCode} onChange={(e) => setReasonCode(e.target.value)}>
          <option value="">고르세요</option>
          {reasons.map((r) => <option key={r.code} value={r.code}>{r.name}{r.sellerFault ? ' (상품 문제)' : ''}</option>)}
        </select>
      </label>
      <label className="claim-field">자세한 내용{reason?.sellerFault ? ' (필수)' : ' (선택)'}
        <textarea value={detail} maxLength={1000} onChange={(e) => setDetail(e.target.value)} placeholder="예: 왼쪽 소매 실밥이 풀려 있어요" />
      </label>
      {reason?.photoRequired !== undefined && (
        <label className="claim-field">사진{reason.photoRequired ? ' (필수, 최대 5장)' : ' (선택, 최대 5장)'}
          <input type="file" accept="image/jpeg,image/png,image/webp" multiple onChange={(e) => setPhotos(Array.from(e.target.files ?? []).slice(0, 5))} />
        </label>
      )}
      <label className="claim-field">회수 장소
        <select value={place} onChange={(e) => setPlace(e.target.value)}>
          {PICKUP_PLACES.map((p) => <option key={p.value} value={p.value}>{p.label}</option>)}
        </select>
        <small className="hint">{form.pickup.name} · ({form.pickup.zipCode}) {form.pickup.address} {form.pickup.detailAddress} — 택배 기사가 내일부터 방문해요</small>
      </label>
      {quote && (
        <div className="quote-box">
          <table><tbody>
            {quote.lines.map((l, i) => <tr key={i}><td>{l.label}</td><td className="num">{formatPrice(l.amount)}</td></tr>)}
            <tr><td><b>{type === 'RETURN' ? '예상 환불' : '차감'}</b></td><td className="num"><b>{formatPrice(type === 'RETURN' ? quote.total : quote.deductionTotal)}</b></td></tr>
          </tbody></table>
          {quote.note && <p className="hint small">{quote.note}</p>}
        </div>
      )}
      {error && <p className="cart-msg warn">{error}</p>}
      <div className="row-buttons">
        <button type="button" className="btn-main" disabled={busy || !ready || (!!reason?.photoRequired && photos.length === 0) || (!!reason?.sellerFault && !detail.trim())}
          onClick={async () => {
            setBusy(true)
            setError(null)
            try {
              const r = await requestClaim(form.orderNo, req, photos)
              onDone(`${label} 신청을 받았어요 (${r.claimNo}). 택배 기사가 방문해 회수해요`)
            } catch (e) { setError(e instanceof ApiError ? e.message : '신청하지 못했어요') }
            finally { setBusy(false) }
          }}>{label} 신청</button>
        <button type="button" className="btn-sub" onClick={onClose}>닫기</button>
      </div>
    </div>
  )
}
