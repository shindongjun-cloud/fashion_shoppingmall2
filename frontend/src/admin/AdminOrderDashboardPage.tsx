import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError } from '../api/auth'
import { fetchDashboard, type Dashboard } from '../api/adminOrder'
import { fetchSales, fetchToday, STATS_ROLES, type SalesRow, type Today } from '../api/stats'
import { ORDER_KEYWORDS } from './orderQuery'
import { useAdmin } from './useAdmin'

// 주문 대시보드 (카페24 "주문 대시보드" 참고): 매출 현황(오늘·이번 달) → 오늘의 할 일 → 오늘 처리한 일·최근 7일·오늘 많이 팔린 상품
// 매출 숫자는 통계를 볼 수 있는 역할(최고 관리자·재무·마케팅·상품MD)에게만 보여요
const won = (n: number) => n.toLocaleString('ko-KR')
const ymd = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
const EMPTY: SalesRow = { period: '', orders: 0, items: 0, itemsTotal: 0, coupon: 0, point: 0, shipping: 0, paid: 0, refunded: 0, net: 0 }
const sum = (rows: SalesRow[]) => rows.reduce((a, r) => ({ ...a, orders: a.orders + r.orders, itemsTotal: a.itemsTotal + r.itemsTotal,
  shipping: a.shipping + r.shipping, paid: a.paid + r.paid, refunded: a.refunded + r.refunded }), EMPTY)

export default function AdminOrderDashboardPage() {
  const { me } = useAdmin()
  const canStats = !!me && STATS_ROLES.includes(me.roleCode)
  const [d, setD] = useState<Dashboard | null>(null)
  const [today, setToday] = useState<Today | null>(null)
  const [sales, setSales] = useState<{ day: SalesRow; month: SalesRow } | null>(null)
  const [updatedAt, setUpdatedAt] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [keyType, setKeyType] = useState('ORDER_NO')
  const [keyword, setKeyword] = useState('')
  const navigate = useNavigate()

  useEffect(() => {
    fetchDashboard().then(setD, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요'))
    if (!canStats) return
    const now = new Date()
    const first = ymd(new Date(now.getFullYear(), now.getMonth(), 1))
    Promise.all([fetchToday(), fetchSales('DAY', ymd(now), ymd(now)), fetchSales('DAY', first, ymd(now))]).then(([t, dayRows, monthRows]) => {
      setToday(t)
      setSales({ day: sum(dayRows), month: sum(monthRows) })
      setUpdatedAt(now.toLocaleString('ko-KR', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' }))
    }, () => { /* 매출은 못 불러와도 할 일은 보여요 */ })
  }, [canStats])

  const find = (e: FormEvent) => {
    e.preventDefault()
    const k = keyword.trim()
    if (k) navigate(`/admin/orders/all?keywordType=${keyType}&keyword=${encodeURIComponent(k)}`)
  }

  const tile = (label: string, n: number | undefined, to: string, alert = false, note?: string) => (
    <Link to={to} className={alert && n ? 'todo-tile alert' : 'todo-tile'}>
      <span>{label}</span>
      <b>{n ?? '-'}</b>
      {note && <small>{note}</small>}
    </Link>
  )
  const maxDay = Math.max(1, ...(today?.last7 ?? []).map((x) => x.paid))

  return (
    <section>
      <div className="dash-top">
        <h1 className="admin-title">주문 대시보드</h1>
        <form className="dash-search" onSubmit={find} role="search">
          <select value={keyType} onChange={(e) => setKeyType(e.target.value)} aria-label="검색 기준">
            {ORDER_KEYWORDS.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
          <input value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder={ORDER_KEYWORDS.find((o) => o.value === keyType)?.placeholder} />
          <button type="submit" aria-label="검색">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"><circle cx="11" cy="11" r="7" /><path d="M20 20l-3.5-3.5" /></svg>
          </button>
        </form>
      </div>
      {error && <div className="form-error"><p>{error}</p></div>}

      {canStats && (
        <div className="todo-card">
          <h2>실시간 매출 현황 <small>{updatedAt ? `${updatedAt} 기준` : '불러오는 중…'}</small></h2>
          <table className="sales-table">
            <thead><tr><th>구분</th><th>오늘</th><th>이번 달</th><th></th></tr></thead>
            <tbody>
              <tr className="hl">
                <td>총 주문 금액 <small className="admin-muted">(상품 + 배송비)</small></td>
                <td><span className="won today">{won((sales?.day.itemsTotal ?? 0) + (sales?.day.shipping ?? 0))}</span>원<br /><span className="cnt">{sales?.day.orders ?? 0}건</span></td>
                <td><span className="won month">{won((sales?.month.itemsTotal ?? 0) + (sales?.month.shipping ?? 0))}</span>원<br /><span className="cnt month">{sales?.month.orders ?? 0}건</span></td>
                <td className="go"><Link to="/admin/orders/all">주문 조회</Link></td>
              </tr>
              <tr className="hl">
                <td>총 실결제 금액 <small className="admin-muted">(할인·적립금 뺀 값)</small></td>
                <td><span className="won today">{won(sales?.day.paid ?? 0)}</span>원</td>
                <td><span className="won month">{won(sales?.month.paid ?? 0)}</span>원</td>
                <td className="go"><Link to="/admin/stats">통계 보기</Link></td>
              </tr>
              <tr>
                <td>총 환불 금액</td>
                <td><span className="won">{won(sales?.day.refunded ?? 0)}</span>원</td>
                <td><span className="won">{won(sales?.month.refunded ?? 0)}</span>원</td>
                <td className="go"><Link to="/admin/claims">환불 조회</Link></td>
              </tr>
            </tbody>
          </table>
        </div>
      )}

      <div className="todo-card">
        <h2>오늘의 할 일 <small>숫자를 누르면 그 목록으로 가요</small></h2>
        <div className="todo-grid">
          {tile('배송 준비중', d?.toPrepare, '/admin/orders/prepare')}
          {tile('배송 보류', d?.onHold, '/admin/orders/prepare?tab=HOLD')}
          {tile('배송 대기', d?.waiting, '/admin/orders/waiting', false, '출고 수')}
          {tile('배송 중', d?.shipping, '/admin/orders/shipping', false, '배송 수')}
          {tile('오늘 출고 기한', d?.dueToday, '/admin/orders/prepare', true)}
          {tile('출고 기한 넘김', d?.overdue, '/admin/orders/prepare', true, '법정 3영업일')}
          {tile('결제 확인 필요', d?.paymentUnknown, '/admin/payments', true)}
          {tile('배송 점검 필요', d?.deliveryIssue, '/admin/orders/shipping?tab=ISSUE', true, '미수령·집하 지연·정체')}
        </div>
      </div>

      {canStats && today && (
        <>
          <div className="todo-card">
            <h2>오늘 처리한 일</h2>
            <div className="todo-grid">
              <div className="todo-tile done"><span>결제 완료</span><b>{today.paidCount}</b></div>
              <div className="todo-tile done"><span>출고(집하)</span><b>{today.shipped}</b></div>
              <div className="todo-tile done"><span>배송 완료</span><b>{today.delivered}</b></div>
              <div className="todo-tile done"><span>취소·교환·반품 접수</span><b>{today.claims}</b></div>
            </div>
          </div>
          <div className="dash-grid">
            <div className="todo-card">
              <h2>최근 7일 실결제 <small>하루 평균 {won(today.avg7)}원</small></h2>
              <div className="dash-bars">
                {today.last7.map((x) => (
                  <div key={x.date} className={x.date === today.date ? 'today' : ''} title={`${x.date} · ${won(x.paid)}원 · ${x.orders}건`}>
                    <i style={{ height: `${Math.round((x.paid / maxDay) * 100)}%` }} />
                    <span>{x.date.slice(5).replace('-', '/')}</span>
                  </div>
                ))}
              </div>
            </div>
            <div className="todo-card">
              <h2>오늘 많이 팔린 상품</h2>
              {today.topToday.length === 0 ? <p className="admin-muted">오늘 팔린 상품이 아직 없어요.</p> : (
                <ol className="dash-list">
                  {today.topToday.slice(0, 5).map((r) => (
                    <li key={r.rank + r.productCode + r.option}>
                      <span className="rk">{r.rank}</span>
                      <span className="nm">{r.productName}<small>{r.option}</small></span>
                      <span>{r.quantity}개</span>
                    </li>
                  ))}
                </ol>
              )}
            </div>
          </div>
        </>
      )}
      <p className="admin-muted">할 일 숫자는 주문 수예요(배송 대기는 출고 수, 배송 중은 배송 수). 출고 기한은 결제일 + 3법정영업일이에요(전자상거래법 15조①, 검증 필요).</p>
    </section>
  )
}
