import { useEffect, useState } from 'react'
import { Link, useLocation } from 'react-router'
import { useAuth } from '../../auth/AuthContext'
import { fetchMyOrderSummary, type MyOrderSummary } from '../../api/order'
import { fetchMyBenefits, type MyBenefits } from '../../api/benefit'
import MyShell from './MyShell'

// 마이 페이지 첫 화면 (lookple 참고): 적립금·쿠폰·총 주문 요약 → 주문 처리 현황(최근 3개월) → 메뉴 카드
// 예치금·관심 상품·1:1 상담·정기배송·무통장 입금 전은 우리 설계에 없어서 넣지 않았어요
const CARDS: [string, string, string, string][] = [
  ['/orders', 'ORDER', '주문 내역 조회', '주문한 상품의 배송 상태와 취소·교환·반품 신청'],
  ['/my/profile', 'PROFILE', '회원 정보', '비밀번호·휴대폰·이메일·마케팅 수신 변경, 회원 탈퇴'],
  ['/my/points', 'MILEAGE', '적립금', '보유·적립 예정·소멸 예정 적립금과 내역'],
  ['/my/coupons', 'COUPON', '쿠폰', '받은 쿠폰과 사용 조건, 사용 기한'],
  ['/my/reviews', 'REVIEW', '내 리뷰', '리뷰를 쓸 수 있는 상품과 내가 쓴 리뷰'],
  ['/my/address', 'ADDRESS', '배송 주소록', '자주 쓰는 배송지 고치기·기본 배송지 정하기'],
  ['/my/agents', 'AI AGENT', 'AI 에이전트', '쇼핑을 맡긴 AI 에이전트 연결 확인·철회'],
]

export default function MyDashboard() {
  const { me } = useAuth()
  const welcome = (useLocation().state as { welcome?: boolean } | null)?.welcome
  const [b, setB] = useState<MyBenefits | null>(null)
  const [s, setS] = useState<MyOrderSummary | null>(null)
  useEffect(() => {
    if (!me) return
    fetchMyBenefits().then(setB, () => {})
    fetchMyOrderSummary().then(setS, () => {})
  }, [me])
  const usable = b ? b.coupons.filter((c) => c.status === 'AVAILABLE').length : null
  const n = (v: number | undefined | null) => (v == null ? '-' : v.toLocaleString())

  return (
    <MyShell en="MY PAGE" title="마이 페이지">
      {welcome && <p className="welcome">가입을 환영해요! 바로 로그인됐어요.</p>}
      <section className="my-summary">
        <Link to="/my/points"><span>가용 적립금</span><b>{n(b?.balance)}<small>P</small></b></Link>
        <Link to="/my/points"><span>적립 예정</span><b>{n(b?.pending)}<small>P</small></b></Link>
        <Link to="/my/coupons"><span>쿠폰</span><b>{n(usable)}<small>장</small></b></Link>
        <Link to="/orders"><span>총 주문</span><b>{n(s?.totalOrders)}<small>회</small></b></Link>
      </section>

      <section className="my-status">
        <h2>나의 주문 처리 현황 <small>최근 3개월 기준</small></h2>
        <div className="my-status-box">
          <ol className="my-steps">
            {([['결제 대기', s?.pending], ['배송 준비중', s?.preparing], ['배송 중', s?.shipping], ['배송 완료', s?.delivered]] as [string, number | undefined][]).map(([l, v]) => (
              <li key={l}><Link to="/orders"><b className={v ? 'on' : ''}>{n(v)}</b><span>{l}</span></Link></li>
            ))}
          </ol>
          <ul className="my-claims">
            <li><span>취소</span><b>{n(s?.canceled)}</b></li>
            <li><span>교환</span><b>{n(s?.exchanged)}</b></li>
            <li><span>반품</span><b>{n(s?.returned)}</b></li>
          </ul>
        </div>
      </section>

      <section className="my-cards">
        {CARDS.map(([to, en, title, desc]) => (
          <Link key={to} to={to} className="my-card">
            <span className="my-en">{en}</span>
            <strong>{title}</strong>
            <p>{desc}</p>
          </Link>
        ))}
      </section>
    </MyShell>
  )
}
