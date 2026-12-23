import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import { useAuth } from '../auth/AuthContext'
import { abandonOrder, confirmOrder, fetchOrder, guestLogout, REFUND_STATUS_LABEL, reportNotReceived, formatDateTime, ITEM_STATUS_LABEL, ORDER_STATUS_LABEL, type OrderDetail, TRACK_STEP_LABEL } from '../api/order'
import { formatPrice } from '../api/product'
import ClaimSection from './ClaimSection'
import RefundAccountSection from './RefundAccountSection'

// 주문 상세: 상품(주문 당시 이름·가격 그대로), 금액, 배송지, 결제 정보. 결제 대기면 남은 시간과 "주문 취소"
export default function OrderDetailPage() {
  const { orderNo = '' } = useParams()
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const { me } = useAuth()
  const guest = me === null   // 로그인하지 않았는데 주문이 보이면 비회원 조회(결제) 세션이에요
  const [order, setOrder] = useState<OrderDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [reportFor, setReportFor] = useState<string | null>(null)   // "못 받았어요" 쓰는 송장번호
  const [detail, setDetail] = useState('')

  const load = () => fetchOrder(orderNo).then(setOrder).catch((e) => {
    if (e instanceof ApiError && e.message === 'LOGIN') {
      // 비회원은 주문 조회(주문번호 + 조회 비밀번호)로, 회원은 로그인으로
      navigate(me === null ? `/guest/lookup?orderNo=${encodeURIComponent(orderNo)}` : `/login?next=/orders/${orderNo}`, { replace: true })
    }
    else setError(e instanceof ApiError ? e.message : '주문을 불러오지 못했어요')
  })
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { load() }, [orderNo])

  if (error) return <div className="form-error"><p>{error}</p><p><Link to={guest ? '/guest/lookup' : '/orders'}>{guest ? '비회원 주문 조회' : '주문 내역'}</Link></p></div>
  if (!order) return <p className="hint">불러오는 중…</p>
  const o = order

  return (
    <section className="order-detail">
      {params.get('paid') === '1' && o.status === 'PAID' && (
        <p className="welcome">결제가 끝났어요. 주문해 주셔서 고마워요!</p>
      )}
      <h1>주문 상세</h1>
      <p className="muted">주문번호 {o.orderNo} · {formatDateTime(o.orderedAt)}</p>
      <p><span className={`order-status ${o.status}`}>{ORDER_STATUS_LABEL[o.status]}</span>
        {o.status === 'PENDING' && <span className="hint"> {formatDateTime(o.paymentExpiresAt)}까지 결제하지 않으면 자동으로 닫혀요</span>}
        {o.status === 'PAID_CANCELED' && <span className="hint"> 결제를 취소하고 결제 수단으로 환불했어요. 카드사에 따라 반영까지 며칠 걸릴 수 있어요</span>}
        {o.shipDueDate && <span className="hint"> · 출고 예정 {o.shipDueDate.replaceAll('-', '.')}까지</span>}
      </p>

      <ul className="checkout-lines">
        {o.lines.map((l) => (
          <li key={l.skuCode}>
            {l.imageUrl ? <img src={l.imageUrl} alt="" /> : <span className="thumb-empty" />}
            <div>
              <Link to={`/products/${l.productCode}`} className="cart-name">{l.productName}</Link>
              <p className="cart-option">{l.colorName} / {l.sizeName} · {l.quantity}개 · {ITEM_STATUS_LABEL[l.status] ?? l.status}</p>
              {l.autoConfirmAt && <p className="hint small">{formatDateTime(l.autoConfirmAt).slice(0, 10)}에 자동으로 구매 확정돼요</p>}
            </div>
            <strong>{formatPrice(l.lineTotal)}</strong>
          </li>
        ))}
      </ul>

      {o.canConfirm && (
        <div className="confirm-box">
          <p>상품을 잘 받으셨나요? 구매 확정하면 교환·반품은 온라인으로 신청할 수 없고 고객센터로 문의해 주셔야 해요.
            확정하지 않으면 배송 완료 7일 뒤 자동으로 확정돼요.</p>
          <button type="button" className="btn-main" disabled={busy} onClick={async () => {
            if (!confirm('구매 확정할까요? 확정 뒤에는 교환·반품을 온라인으로 신청할 수 없어요.')) return
            setBusy(true)
            try { await confirmOrder(o.orderNo); await load() }
            catch (e) { setError(e instanceof ApiError ? e.message : '구매 확정하지 못했어요') }
            finally { setBusy(false) }
          }}>구매 확정</button>
        </div>
      )}

      <div className="detail-grid">
        <div>
          <h2>결제 금액</h2>
          <dl>
            <dt>상품 금액</dt><dd>{formatPrice(o.itemsTotal)}</dd>
            <dt>배송비</dt><dd>{o.shippingFee === 0 ? '무료' : formatPrice(o.shippingFee)}</dd>
            {o.surchargeFee > 0 && <><dt>지역 추가 배송비</dt><dd>{formatPrice(o.surchargeFee)}</dd></>}
            {o.couponDiscount > 0 && <><dt>쿠폰 할인</dt><dd>-{formatPrice(o.couponDiscount)}</dd></>}
            {o.pointUsed > 0 && <><dt>적립금 사용</dt><dd>-{formatPrice(o.pointUsed)}</dd></>}
            {o.shippingDiscount > 0 && <><dt>배송비 쿠폰</dt><dd>-{formatPrice(o.shippingDiscount)}</dd></>}
            <dt><strong>합계</strong></dt><dd><strong>{formatPrice(o.finalAmount)}</strong></dd>
          </dl>
          {o.payment && o.payment.status === 'DONE' && (
            <p className="muted">
              {o.payment.method}{o.payment.cardInfo ? ` (${o.payment.cardInfo})` : ''} · {formatDateTime(o.payment.approvedAt)}
              {o.payment.receiptUrl && <> · <a href={o.payment.receiptUrl} target="_blank" rel="noreferrer">영수증</a></>}
            </p>
          )}
          {o.refunds.map((r) => (
            <p key={r.refundNo} className="muted">
              환불 {formatPrice(r.amount)} · {REFUND_STATUS_LABEL[r.status] ?? r.status}
              {r.completedAt && <> · {formatDateTime(r.completedAt)}</>}
            </p>
          ))}
          {o.status === 'PENDING' && o.payment?.failMessage && <p className="cart-msg warn">{o.payment.failMessage}</p>}
        </div>
        <div>
          <h2>배송지</h2>
          <p>{o.recipientName} · {o.recipientPhone}</p>
          <p>({o.zipCode}) {o.roadAddress} {o.detailAddress}</p>
          {o.deliveryRequest && <p className="muted">요청: {o.deliveryRequest}</p>}
          {o.trackings.map((t) => (
            <div key={t.trackingNo}>
              <p className="tracking">
                {t.deliveredAt ? '배송 완료' : '배송 중'} · {t.carrierName} <span className="mono">{t.trackingNo}</span>{' '}
                {t.url && <a href={t.url} target="_blank" rel="noreferrer">배송 조회</a>}
                {t.canReportNotReceived && reportFor !== t.trackingNo && (
                  <> · <button type="button" className="link-button" onClick={() => { setReportFor(t.trackingNo); setDetail('') }}>못 받았어요</button></>
                )}
              </p>
              <ol className="track-steps" aria-label="배송 단계">
                {(['PICKED_UP', 'IN_TRANSIT', 'OUT_FOR_DELIVERY', 'DELIVERED'] as const).map((st) => {
                  const done = t.steps.find((s) => s.status === st)
                  return (
                    <li key={st} className={done ? 'done' : ''}>
                      <span className="track-dot" />
                      <span className="track-label">{TRACK_STEP_LABEL[st]}</span>
                      <span className="track-time">{done ? formatDateTime(done.at) : ''}</span>
                    </li>
                  )
                })}
              </ol>
              {t.notReceivedResolved && (
                <p className="hint small">못 받았다고 알려 주신 건은 고객센터에서 확인을 마쳤어요. 다시 문제가 있으면 고객센터로 문의해 주세요.</p>
              )}
              {t.notReceivedReportedAt && (
                <p className="hint small">{formatDateTime(t.notReceivedReportedAt)}에 못 받았다고 알려 주셨어요. 고객센터에서 확인하는 동안은 자동 구매 확정을 멈춰요.</p>
              )}
              {reportFor === t.trackingNo && (
                <div className="report-box">
                  <p className="hint small">문 앞·경비실·택배함을 먼저 확인해 주세요. 알려 주시면 고객센터가 택배사에 확인하고 연락드려요. 확인하는 동안은 자동 구매 확정을 멈춰요.</p>
                  <textarea value={detail} maxLength={500} onChange={(e) => setDetail(e.target.value)} placeholder="상황을 적어 주세요 (선택, 예: 배송 완료라는데 문 앞에 없어요)" />
                  <div className="row-buttons">
                    <button type="button" className="btn-main" disabled={busy} onClick={async () => {
                      setBusy(true)
                      try { await reportNotReceived(o.orderNo, detail.trim()); setReportFor(null); await load() }
                      catch (e) { setError(e instanceof ApiError ? e.message : '알리지 못했어요') }
                      finally { setBusy(false) }
                    }}>알리기</button>
                    <button type="button" className="btn-sub" onClick={() => setReportFor(null)}>닫기</button>
                  </div>
                </div>
              )}
            </div>
          ))}
        </div>
      </div>

      {!guest && o.status === 'PAID' && <RefundAccountSection orderNo={o.orderNo} />}
      {o.status !== 'PENDING' && o.status !== 'EXPIRED' && <ClaimSection orderNo={o.orderNo} onChanged={() => { void load() }} />}

      {o.status === 'PENDING' && (
        <div className="row-buttons">
          <Link to="/checkout" className="btn-main">다시 결제하기</Link>
          <button type="button" className="btn-sub" disabled={busy} onClick={async () => {
            if (!confirm('이 주문을 취소할까요? 잡아 둔 재고가 풀려요.')) return
            setBusy(true)
            try { await abandonOrder(o.orderNo); await load() } catch (e) { setError(e instanceof ApiError ? e.message : '취소하지 못했어요') } finally { setBusy(false) }
          }}>주문 취소</button>
        </div>
      )}
      {guest ? (
        <p className="row-buttons">
          <span className="hint">비회원 주문을 보고 있어요. 공용 컴퓨터라면 다 본 뒤 조회를 끝내 주세요.</span>
          <button type="button" className="btn-sub" onClick={async () => { await guestLogout().catch(() => null); navigate('/', { replace: true }) }}>조회 끝내기</button>
        </p>
      ) : <p><Link to="/orders">← 주문 내역</Link></p>}
    </section>
  )
}
