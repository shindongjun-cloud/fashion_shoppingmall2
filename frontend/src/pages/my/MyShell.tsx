import { useState, type ReactNode } from 'react'
import { Link, NavLink, Navigate, useLocation, useNavigate } from 'react-router'
import { useAuth } from '../../auth/AuthContext'

// 마이 페이지 공통 틀 (lookple 마이 페이지 참고): 위 제목(영문 + 한글) + 왼쪽 메뉴 + 본문. 휴대폰에서는 메뉴가 가로로 밀려요
const MENU: [string, string, boolean?][] = [
  ['/my', '마이 페이지', true], ['/orders', '주문 내역 조회'], ['/my/profile', '회원 정보'], ['/my/points', '적립금'], ['/my/coupons', '쿠폰'],
  ['/my/reviews', '내 리뷰'], ['/my/address', '배송 주소록'], ['/my/agents', 'AI 에이전트'],
]

export default function MyShell({ en, title, children }: { en: string; title: string; children: ReactNode }) {
  const { me, signOut } = useAuth()
  const location = useLocation()
  const navigate = useNavigate()
  const [busy, setBusy] = useState(false)
  if (me === undefined) return <p className="empty">확인 중…</p>
  if (me === null) return <Navigate to={`/login?next=${encodeURIComponent(location.pathname)}`} replace />
  const out = async () => {
    setBusy(true)
    try { navigate('/', { replace: true }); await signOut() } finally { setBusy(false) }   // 먼저 화면을 옮기고 로그아웃
  }
  return (
    <div className="my-wrap">
      <nav className="my-crumb" aria-label="현재 위치"><Link to="/">HOME</Link><span>/</span><Link to="/my">MY PAGE</Link>
        {location.pathname !== '/my' && <><span>/</span><b>{en}</b></>}</nav>
      <header className="my-head">
        <p className="my-en">{en}</p>
        <h1>{title}</h1>
      </header>
      <div className="my-body">
        <aside className="my-side">
          <p className="my-hello"><b>{me.nameMasked}</b>님</p>
          <nav aria-label="마이 페이지 메뉴">
            {MENU.map(([to, label, end]) => <NavLink key={to} to={to} end={end}>{label}</NavLink>)}
            <button type="button" className="my-out" onClick={out} disabled={busy}>로그아웃</button>
          </nav>
        </aside>
        <div className="my-main">{children}</div>
      </div>
    </div>
  )
}
