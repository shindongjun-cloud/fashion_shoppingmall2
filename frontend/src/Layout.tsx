import { useEffect, useState } from 'react'
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router'
import { fetchCategories, type CategoryNode } from './api/product'
import AuthProvider from './auth/AuthProvider'
import CartProvider from './cart/CartProvider'
import { useCart } from './cart/CartContext'
import { useAuth } from './auth/AuthContext'

// 상품 검색: 이름·상품 코드에 단어가 모두 들어간 상품 (띄어쓰기로 5단어까지)
function SearchBox() {
  const navigate = useNavigate()
  const [q, setQ] = useState('')
  return (
    <form className="search-box" role="search" onSubmit={(e) => { e.preventDefault(); const t = q.trim(); if (t) navigate(`/?q=${encodeURIComponent(t)}`) }}>
      <input type="search" value={q} maxLength={50} placeholder="상품 검색" aria-label="상품 검색" onChange={(e) => setQ(e.target.value)} />
      <button type="submit" aria-label="검색">검색</button>
    </form>
  )
}

// 모든 화면 공통: 위쪽 메뉴(대분류 → 소분류) + 로그인 메뉴 + 아래쪽 안내
export default function Layout() {
  return (
    <AuthProvider>
      <CartProvider>
        <Shell />
      </CartProvider>
    </AuthProvider>
  )
}

// 로그인 전: 로그인 · 회원가입 / 로그인 후: 홍*동님 · 로그아웃. 장바구니(담은 종류 수)는 둘 다
function UserMenu() {
  const { me, signOut } = useAuth()
  const { cart } = useCart()
  if (me === undefined) return <div className="user-menu" />
  const count = cart.lines.length
  return (
    <div className="user-menu">
      <Link to="/cart" className="cart-link" aria-label={`장바구니 ${count}종`}>장바구니{count > 0 && <span className="cart-badge">{count}</span>}</Link>
      {me ? (
        <>
          <Link to="/orders">주문내역</Link>
          <Link to="/my">{me.nameMasked}님</Link>
          <button type="button" onClick={() => { signOut().catch(() => {}) }}>로그아웃</button>
        </>
      ) : (
        <>
          <Link to="/guest/lookup">주문조회</Link>
          <Link to="/login">로그인</Link>
          <Link to="/signup">회원가입</Link>
        </>
      )}
    </div>
  )
}

function Shell() {
  const [categories, setCategories] = useState<CategoryNode[]>([])
  const [open, setOpen] = useState<string | null>(null)   // 휴대폰에서 펼친 대분류
  const location = useLocation()

  useEffect(() => {
    const ctrl = new AbortController()
    fetchCategories(ctrl.signal).then(setCategories).catch(() => {})
    return () => ctrl.abort()
  }, [])

  // 다른 화면으로 가면 펼친 메뉴를 닫아요 (렌더 중에 비교해서 바로 반영)
  const [lastPath, setLastPath] = useState(location.pathname)
  if (lastPath !== location.pathname) {
    setLastPath(location.pathname)
    setOpen(null)
  }

  return (
    <>
      <header className="header">
        <div className="header-inner">
          <Link to="/" className="logo">MEN'S DAILY</Link>
          {/* 마우스를 올리면 열기는 마우스만: 휴대폰 터치는 "들어감 + 누름"이 함께 와서 열자마자 닫히던 문제 */}
          <nav className="menu" aria-label="카테고리">
            {categories.map((top) => (
              <div key={top.code} className={`menu-item${open === top.code ? ' open' : ''}`}
                   onPointerLeave={(e) => { if (e.pointerType === 'mouse') setOpen((o) => (o === top.code ? null : o)) }}>
                <button type="button" className="menu-top" aria-expanded={open === top.code}
                        onClick={() => setOpen((o) => (o === top.code ? null : top.code))}
                        onPointerEnter={(e) => { if (e.pointerType === 'mouse') setOpen(top.code) }}>
                  {top.name}
                </button>
                <div className="submenu">
                  <NavLink to={`/category/${top.code}`} end>전체</NavLink>
                  {top.children.map((c) => (
                    <NavLink key={c.code} to={`/category/${c.code}`}>{c.name}</NavLink>
                  ))}
                </div>
              </div>
            ))}
          </nav>
          <SearchBox />
          <UserMenu />
        </div>
      </header>
      <main className="page">
        <Outlet context={categories} />
      </main>
      <footer className="footer">
        포트폴리오용 데모 쇼핑몰입니다. 실제로 판매하지 않아요. 상품 사진: <a href="https://unsplash.com/?utm_source=portfolio_fashion_demo&utm_medium=referral" target="_blank" rel="noreferrer">Unsplash</a> (작가는 각 상품 사진 아래)
      </footer>
    </>
  )
}
