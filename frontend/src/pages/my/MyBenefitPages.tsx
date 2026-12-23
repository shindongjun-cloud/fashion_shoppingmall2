import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { COUPON_STATUS_LABEL, fetchMyBenefits, type MyBenefits } from '../../api/benefit'
import { AddressBox, AgentGrantsBox } from '../MyAccountSections'
import MyShell from './MyShell'

function useBenefits() {
  const [b, setB] = useState<MyBenefits | null>(null)
  useEffect(() => { fetchMyBenefits().then(setB, () => {}) }, [])
  return b
}

// 적립금: 보유·적립 예정·30일 안 소멸 예정 + 내역
export function MyPointsPage() {
  const b = useBenefits()
  return (
    <MyShell en="MILEAGE" title="적립금">
      <section className="my-summary three">
        <div><span>가용 적립금</span><b>{b ? b.balance.toLocaleString() : '-'}<small>P</small></b></div>
        <div><span>적립 예정</span><b>{b ? b.pending.toLocaleString() : '-'}<small>P</small></b><em>구매 확정 때 적립</em></div>
        <div><span>30일 안 소멸 예정</span><b>{b ? b.expiringSoon.toLocaleString() : '-'}<small>P</small></b></div>
      </section>
      <section className="my-section">
        <h2>적립금 내역</h2>
        <table className="my-table">
          <thead><tr><th>날짜</th><th>내용</th><th className="num">적립금</th><th className="num">잔액</th></tr></thead>
          <tbody>
            {b?.ledger.map((l, i) => (
              <tr key={i}>
                <td>{l.at.slice(0, 10).replaceAll('-', '.')}</td>
                <td>{l.type}{l.orderNo && <Link to={`/orders/${l.orderNo}`} className="muted"> · {l.orderNo}</Link>}{!l.orderNo && l.reason && <span className="muted"> · {l.reason}</span>}</td>
                <td className={`num ${l.change < 0 ? 'minus' : 'plus'}`}>{l.change > 0 ? '+' : ''}{l.change.toLocaleString()}P</td>
                <td className="num">{l.balanceAfter.toLocaleString()}P</td>
              </tr>
            ))}
            {b && b.ledger.length === 0 && <tr><td colSpan={4} className="my-empty">적립금 내역이 없어요.</td></tr>}
          </tbody>
        </table>
        <ul className="my-notes">
          <li>적립금은 1,000P 이상일 때 10P 단위로 쓸 수 있어요.</li>
          {b && b.pointRate < 100 && <li>한 주문에는 상품 금액(쿠폰 할인 뒤)의 {b.pointRate}%까지 쓸 수 있어요.</li>}
          <li>구매 적립은 구매 확정일부터 12개월, 그 밖의 적립은 6개월 동안 쓸 수 있어요.</li>
          <li>리뷰를 쓰면 글 100P · 사진 500P를 구매 확정 때 적립해 드려요. <Link to="/my/reviews">리뷰 쓰기 →</Link></li>
        </ul>
      </section>
    </MyShell>
  )
}

// 쿠폰: 사용 가능한 쿠폰 먼저
export function MyCouponsPage() {
  const b = useBenefits()
  const list = b ? [...b.coupons].sort((x, y) => Number(y.status === 'AVAILABLE') - Number(x.status === 'AVAILABLE')) : []
  const usable = list.filter((c) => c.status === 'AVAILABLE').length
  return (
    <MyShell en="COUPON" title="쿠폰">
      <section className="my-section">
        <h2>보유 쿠폰 <small>사용 가능 {usable}장</small></h2>
        {b && list.length === 0 && <p className="my-empty box">받은 쿠폰이 없어요.</p>}
        <ul className="my-coupons">
          {list.map((c) => (
            <li key={c.couponIssueId} className={c.status === 'AVAILABLE' ? '' : 'off'}>
              <strong>{c.name}</strong>
              <span>{c.condition}</span>
              <small>{COUPON_STATUS_LABEL[c.status] ?? c.status} · {c.expiresAt.slice(0, 10).replaceAll('-', '.')}까지</small>
            </li>
          ))}
        </ul>
        <ul className="my-notes"><li>쿠폰은 주문서에서 골라 써요. 주문을 취소하면 기한이 남은 쿠폰은 돌려드려요.</li></ul>
      </section>
    </MyShell>
  )
}

export function MyAddressPage() {
  return <MyShell en="ADDRESS" title="배송 주소록"><AddressBox /></MyShell>
}

export function MyAgentsPage() {
  return <MyShell en="AI AGENT" title="AI 에이전트"><AgentGrantsBox /></MyShell>
}
