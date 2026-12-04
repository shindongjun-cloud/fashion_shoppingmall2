import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError } from '../api/auth'
import { fetchOrders, formatDateTime, ORDER_STATUS_LABEL, type OrderListItem } from '../api/order'
import { formatPrice } from '../api/product'

// 내 주문 목록: 결제 완료 + 결제 대기만 (결제 없이 닫힌 시도는 보여 주지 않아요)
export default function OrdersPage() {
  const navigate = useNavigate()
  const [orders, setOrders] = useState<OrderListItem[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    fetchOrders().then(setOrders).catch((e) => {
      if (e instanceof ApiError && e.message === 'LOGIN') navigate('/login?next=/orders', { replace: true })
      else setError('주문 내역을 불러오지 못했어요')
    })
  }, [navigate])

  if (error) return <div className="form-error"><p>{error}</p></div>
  if (!orders) return <p className="hint">불러오는 중…</p>
  return (
    <section className="orders">
      <h1>주문 내역</h1>
      {orders.length === 0 ? (
        <div className="cart-empty"><p>주문한 상품이 없어요.</p><Link to="/" className="btn-sub">상품 보러 가기</Link></div>
      ) : (
        <ul className="order-list">
          {orders.map((o) => (
            <li key={o.orderNo}>
              <Link to={`/orders/${o.orderNo}`}>
                <span className="muted">{formatDateTime(o.orderedAt)} · 주문번호 {o.orderNo}</span>
                <strong>{o.orderName}</strong>
                <span>{o.itemCount}개 · {formatPrice(o.finalAmount)}</span>
                <span className={`order-status ${o.status}`}>{ORDER_STATUS_LABEL[o.status]}</span>
              </Link>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}
