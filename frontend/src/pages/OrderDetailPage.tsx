import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import { abandonOrder, fetchOrder, formatDateTime, ITEM_STATUS_LABEL, ORDER_STATUS_LABEL, type OrderDetail } from '../api/order'
import { formatPrice } from '../api/product'

// 주문 상세: 상품(주문 당시 이름·가격 그대로), 금액, 배송지, 결제 정보. 결제 대기면 남은 시간과 "주문 취소"
export default function OrderDetailPage() {
  const { orderNo = '' } = useParams()
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const [order, setOrder] = useState<OrderDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const load = () => fetchOrder(orderNo).then(setOrder).catch((e) => {
    if (e instanceof ApiError && e.message === 'LOGIN') navigate(`/login?next=/orders/${orderNo}`, { replace: true })
    else setError(e instanceof ApiError ? e.message : '주문을 불러오지 못했어요')
  })
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { load() }, [orderNo])

  if (error) return <div className="form-error"><p>{error}</p><p><Link to="/orders">주문 내역</Link></p></div>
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
        {o.shipDueDate && <span className="hint"> · 출고 예정 {o.shipDueDate.replaceAll('-', '.')}까지</span>}
      </p>

      <ul className="checkout-lines">
        {o.lines.map((l) => (
          <li key={l.skuCode}>
            {l.imageUrl ? <img src={l.imageUrl} alt="" /> : <span className="thumb-empty" />}
            <div>
              <Link to={`/products/${l.productCode}`} className="cart-name">{l.productName}</Link>
              <p className="cart-option">{l.colorName} / {l.sizeName} · {l.quantity}개 · {ITEM_STATUS_LABEL[l.status] ?? l.status}</p>
            </div>
            <strong>{formatPrice(l.lineTotal)}</strong>
          </li>
        ))}
      </ul>

      <div className="detail-grid">
        <div>
          <h2>결제 금액</h2>
          <dl>
            <dt>상품 금액</dt><dd>{formatPrice(o.itemsTotal)}</dd>
            <dt>배송비</dt><dd>{o.shippingFee === 0 ? '무료' : formatPrice(o.shippingFee)}</dd>
            {o.surchargeFee > 0 && <><dt>지역 추가 배송비</dt><dd>{formatPrice(o.surchargeFee)}</dd></>}
            <dt><strong>합계</strong></dt><dd><strong>{formatPrice(o.finalAmount)}</strong></dd>
          </dl>
          {o.payment && o.payment.status === 'DONE' && (
            <p className="muted">
              {o.payment.method}{o.payment.cardInfo ? ` (${o.payment.cardInfo})` : ''} · {formatDateTime(o.payment.approvedAt)}
              {o.payment.receiptUrl && <> · <a href={o.payment.receiptUrl} target="_blank" rel="noreferrer">영수증</a></>}
            </p>
          )}
          {o.status === 'PENDING' && o.payment?.failMessage && <p className="cart-msg warn">{o.payment.failMessage}</p>}
        </div>
        <div>
          <h2>배송지</h2>
          <p>{o.recipientName} · {o.recipientPhone}</p>
          <p>({o.zipCode}) {o.roadAddress} {o.detailAddress}</p>
          {o.deliveryRequest && <p className="muted">요청: {o.deliveryRequest}</p>}
        </div>
      </div>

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
      <p><Link to="/orders">← 주문 내역</Link></p>
    </section>
  )
}
