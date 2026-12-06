import { useEffect, useRef, useState } from 'react'
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router'
import { fetchCategories, type CategoryNode } from './api/product'
import AuthProvider from './auth/AuthProvider'
import CartProvider from './cart/CartProvider'
import { useCart } from './cart/CartContext'
import { useAuth } from './auth/AuthContext'

// SLOW ARCHIVE: 고객 화면 공통 틀 (위쪽 메뉴 · 검색 · 계정 · 장바구니 + 아래쪽 안내)
export default function Layout() {
  return (
    <AuthProvider>
      <CartProvider>
        <Shell />
      </CartProvider>
    </AuthProvider>
  )
}

const Icon = {
  search: <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="10.5" cy="10.5" r="6.5" /><path d="M15.5 15.5 21 21" /></svg>,
  user: <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="8" r="4" /><path d="M4 21c1.2-4 4.4-6 8-6s6.8 2 8 6" /></svg>,
  bag: <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 8h14l-1 13H6L5 8Z" /><path d="M9 8V6a3 3 0 0 1 6 0v2" /></svg>,
  close: <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 5l14 14M19 5 5 19" /></svg>,
}

// 검색: 이름·상품 코드에 단어가 모두 들어간 상품 (띄어쓰기로 5단어까지)
function SearchPanel({ onClose }: { onClose: () => void }) {
  const navigate = useNavigate()
  const [q, setQ] = useState('')
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => { input.current?.focus() }, [])
  return (
    <div className="sa-search">
      <form role="search" onSubmit={(e) => { e.preventDefault(); const t = q.trim(); if (t) { navigate(`/shop?q=${encodeURIComponent(t)}`); onClose() } }}>
        <input ref={input} type="search" value={q} maxLength={50} placeholder="상품 이름으로 검색 (예: cashmere, shirt)" aria-label="상품 검색"
               onChange={(e) => setQ(e.target.value)} onKeyDown={(e) => { if (e.key === 'Escape') onClose() }} />
        <button type="submit" className="sa-search-go">SEARCH</button>
        <button type="button" className="sa-icon" aria-label="검색 닫기" onClick={onClose}>{Icon.close}</button>
      </form>
    </div>
  )
}

// 계정: 아이콘에 마우스를 올리거나 누르면 메뉴 (로그인 전: 로그인·회원가입·비회원 주문조회 / 후: 내 정보·주문내역·로그아웃)
function AccountMenu() {
  const { me, signOut } = useAuth()
  const [open, setOpen] = useState(false)
  if (me === undefined) return <span className="sa-icon" />
  return (
    <div className={`sa-account${open ? ' open' : ''}`} onPointerLeave={(e) => { if (e.pointerType === 'mouse') setOpen(false) }}>
      <button type="button" className="sa-icon" aria-label="계정 메뉴" aria-expanded={open} onClick={() => setOpen((o) => !o)}
              onPointerEnter={(e) => { if (e.pointerType === 'mouse') setOpen(true) }}>{Icon.user}</button>
      <div className="sa-account-menu" onClick={() => setOpen(false)}>
        {me ? (
          <>
            <p className="sa-hello">{me.nameMasked}님</p>
            <Link to="/my">내 정보</Link>
            <Link to="/orders">주문내역</Link>
            <Link to="/my/reviews">리뷰</Link>
            <button type="button" onClick={() => { signOut().catch(() => {}) }}>로그아웃</button>
          </>
        ) : (
          <>
            <Link to="/login">로그인</Link>
            <Link to="/signup">회원가입</Link>
            <Link to="/guest/lookup">비회원 주문조회</Link>
          </>
        )}
      </div>
    </div>
  )
}

function CartIcon() {
  const { cart } = useCart()
  const count = cart.lines.length
  return (
    <Link to="/cart" className="sa-icon sa-cart" aria-label={`장바구니 ${count}종`}>
      {Icon.bag}{count > 0 && <span className="sa-badge">{count}</span>}
    </Link>
  )
}

function Shell() {
  const [categories, setCategories] = useState<CategoryNode[]>([])
  const [open, setOpen] = useState<string | null>(null)   // 휴대폰에서 펼친 대분류
  const [searching, setSearching] = useState(false)
  const location = useLocation()
  const home = location.pathname === '/'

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
  useEffect(() => { window.scrollTo(0, 0) }, [location.pathname])

  return (
    <div className="shop">
      <header className="sa-header">
        <div className="sa-header-inner">
          <Link to="/" className="sa-logo" aria-label="SLOW ARCHIVE 홈">SLOW ARCHIVE</Link>
          {/* 마우스를 올리면 열기는 마우스만: 휴대폰 터치는 "들어감 + 누름"이 함께 와서 열자마자 닫히던 문제 */}
          <nav className="sa-nav" aria-label="카테고리">
            <NavLink to="/shop" end className="sa-nav-top">New</NavLink>
            {categories.map((top) => (
              <div key={top.code} className={`sa-nav-item${open === top.code ? ' open' : ''}`}
                   onPointerLeave={(e) => { if (e.pointerType === 'mouse') setOpen((o) => (o === top.code ? null : o)) }}>
                <button type="button" className="sa-nav-top" aria-expanded={open === top.code}
                        onClick={() => setOpen((o) => (o === top.code ? null : top.code))}
                        onPointerEnter={(e) => { if (e.pointerType === 'mouse') setOpen(top.code) }}>
                  {top.name}
                </button>
                <div className="sa-sub">
                  <NavLink to={`/category/${top.code}`} end>전체 보기</NavLink>
                  {top.children.map((c) => (
                    <NavLink key={c.code} to={`/category/${c.code}`}>{c.name}</NavLink>
                  ))}
                </div>
              </div>
            ))}
          </nav>
          <div className="sa-icons">
            <button type="button" className="sa-icon" aria-label="검색" onClick={() => setSearching((s) => !s)}>{Icon.search}</button>
            <AccountMenu />
            <CartIcon />
          </div>
        </div>
        {searching && <SearchPanel onClose={() => setSearching(false)} />}
      </header>
      <main className={home ? 'sa-home' : 'page'}>
        <Outlet context={categories} />
      </main>
      <footer className="sa-footer">
        <div className="sa-footer-inner">
          <div>
            <p className="sa-footer-logo">SLOW ARCHIVE</p>
            <p className="sa-footer-tag">CLOTHING FOR EVERYDAY LIFE</p>
          </div>
          <div className="sa-footer-links">
            {categories.map((t) => <Link key={t.code} to={`/category/${t.code}`}>{t.name}</Link>)}
          </div>
          <div className="sa-footer-links">
            <Link to="/guest/lookup">비회원 주문조회</Link>
            <Link to="/orders">주문내역</Link>
            <Link to="/my">내 정보</Link>
          </div>
        </div>
        <p className="sa-footer-note">포트폴리오용 데모 쇼핑몰입니다. 실제로 판매하지 않아요. 상품·화보 사진은 데모 표시용이에요.
          메일·문자는 실제로 보내지 않고 <a href="http://localhost:8025" target="_blank" rel="noreferrer">데모 메일함</a>에서 볼 수 있어요.</p>
      </footer>
    </div>
  )
}
