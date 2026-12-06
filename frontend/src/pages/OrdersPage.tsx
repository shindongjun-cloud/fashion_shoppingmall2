import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError } from '../api/auth'
import { claimGuestOrder, fetchOrders, formatDateTime, ORDER_STATUS_LABEL, type OrderListItem } from '../api/order'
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
      <ClaimGuestOrder onDone={(no) => navigate(`/orders/${encodeURIComponent(no)}`)} />
    </section>
  )
}

// 비회원으로 주문한 것을 내 계정으로 가져오기: 결제한 주문만, 한 번만. 가져오면 비회원 조회는 끝나요
function ClaimGuestOrder({ onDone }: { onDone: (orderNo: string) => void }) {
  const [open, setOpen] = useState(false)
  const [orderNo, setOrderNo] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  if (!open) return <p><button type="button" className="link" onClick={() => setOpen(true)}>+ 비회원으로 주문한 것 가져오기</button></p>
  return (
    <form className="address-form" onSubmit={async (e) => {
      e.preventDefault()
      setBusy(true)
      setError(null)
      try {
        const r = await claimGuestOrder(orderNo.trim(), password)
        onDone(r.orderNo)
      } catch (err) {
        setError(err instanceof ApiError ? err.message : '가져오지 못했어요')
        setPassword('')
      } finally {
        setBusy(false)
      }
    }}>
      <h2>비회원 주문 가져오기</h2>
      <p className="hint small">주문번호와 주문할 때 정한 조회 비밀번호를 넣어 주세요. 결제한 주문만, 한 번만 가져올 수 있어요.
        가져오면 비회원 주문 조회는 더 쓸 수 없고 이 계정에서 보고 취소·반품해요. 적립금·리뷰는 생기지 않아요.</p>
      <div className="grid-2">
        <label>주문번호<input value={orderNo} onChange={(e) => setOrderNo(e.target.value)} placeholder="20261206-12345678" autoComplete="off" /></label>
        <label>조회 비밀번호<input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="off" /></label>
      </div>
      {error && <div className="form-error"><p>{error}</p></div>}
      <div className="row-buttons">
        <button type="submit" className="btn-sub" disabled={busy || !orderNo.trim() || !password}>가져오기</button>
        <button type="button" className="link" onClick={() => setOpen(false)}>닫기</button>
      </div>
    </form>
  )
}
