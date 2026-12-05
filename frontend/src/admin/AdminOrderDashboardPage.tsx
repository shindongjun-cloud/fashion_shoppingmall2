import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError } from '../api/auth'
import { fetchDashboard, type Dashboard } from '../api/adminOrder'

// 주문 대시보드 (카페24 "주문 대시보드 > 오늘의 할 일" 참고). 매출 현황은 통계 단계에서
export default function AdminOrderDashboardPage() {
  const [d, setD] = useState<Dashboard | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [orderNo, setOrderNo] = useState('')
  const navigate = useNavigate()

  useEffect(() => {
    fetchDashboard().then(setD, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요'))
  }, [])

  const find = (e: FormEvent) => {
    e.preventDefault()
    const k = orderNo.trim()
    if (k) navigate(`/admin/orders/prepare?keywordType=ORDER_NO&keyword=${encodeURIComponent(k)}`)
  }

  const tile = (label: string, n: number | undefined, to: string, alert = false, note?: string) => (
    <Link to={to} className={alert && n ? 'todo-tile alert' : 'todo-tile'}>
      <span>{label}</span>
      <b>{n ?? '-'}</b>
      {note && <small>{note}</small>}
    </Link>
  )

  return (
    <section>
      <h1 className="admin-title">주문 대시보드</h1>
      <form className="admin-search" onSubmit={find}>
        <input value={orderNo} onChange={(e) => setOrderNo(e.target.value)} placeholder="주문번호 (예: 20261204-12345678)" />
        <button type="submit" className="btn-sub">찾기</button>
      </form>
      {error && <div className="form-error"><p>{error}</p></div>}

      <div className="todo-card">
        <h2>오늘의 할 일</h2>
        <div className="todo-grid">
          {tile('배송 준비중', d?.toPrepare, '/admin/orders/prepare')}
          {tile('배송 보류', d?.onHold, '/admin/orders/prepare?tab=HOLD')}
          {tile('배송 대기', d?.waiting, '/admin/orders/waiting', false, '출고 수')}
          {tile('배송 중', d?.shipping, '/admin/orders/shipping', false, '배송 수')}
          {tile('오늘 출고 기한', d?.dueToday, '/admin/orders/prepare', true)}
          {tile('출고 기한 넘김', d?.overdue, '/admin/orders/prepare', true, '법정 3영업일')}
          {tile('결제 확인 필요', d?.paymentUnknown, '/admin/payments', true)}
          {tile('배송 점검 필요', d?.deliveryIssue, '/admin/orders/shipping?tab=ISSUE', true, '미수령 신고·집하 지연·정체')}
        </div>
      </div>
      <p className="admin-muted">숫자는 주문 수예요(배송 대기는 출고 수, 배송 중은 배송 수). 출고 기한은 결제일 + 3법정영업일이에요(전자상거래법 15조①).</p>
    </section>
  )
}
