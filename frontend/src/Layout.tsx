import { useEffect, useState } from 'react'
import { Link, NavLink, Outlet, useLocation } from 'react-router'
import { fetchCategories, type CategoryNode } from './api/product'

// 모든 화면 공통: 위쪽 메뉴(대분류 → 소분류) + 아래쪽 안내
export default function Layout() {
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
