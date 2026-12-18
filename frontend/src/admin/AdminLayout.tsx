import { useCallback, useEffect, useState } from 'react'
import { Link, NavLink, Navigate, Outlet, useLocation, useNavigate } from 'react-router'
import { adminLogout, fetchAdminMe, type AdminMe } from '../api/admin'
import { PURCHASE_VIEW_ROLES } from '../api/purchase'
import { STATS_ROLES, WITHDRAWAL_ROLES } from '../api/stats'
import type { AdminCtx } from './useAdmin'

// 관리자 화면 공통 틀: 위 막대(로고·계정) + 왼쪽 업무별 메뉴(카페24 관리자 참고) + 본문.
// - 로그인 안 했으면 → /admin/login
// - 첫 설정 전(임시 비밀번호)이면 → /admin/setup 만 쓸 수 있어요 (AD-73)

const ORDER_ROLES = ['SUPER', 'CS', 'WAREHOUSE']   // 백엔드 AdminOrderService.VIEW_ROLES와 같게
const PRODUCT_ROLES = ['SUPER', 'PRODUCT_MD', 'CS', 'WAREHOUSE', 'MARKETING']
const INVENTORY_ROLES = ['SUPER', 'WAREHOUSE', 'PRODUCT_MD', 'CS']
const BENEFIT_ROLES = ['SUPER', 'MARKETING', 'CS', 'FINANCE']
const CUSTOMER_ROLES = ['SUPER', 'CS']   // 백엔드 AdminCustomerService.CUSTOMER_ROLES와 같게

export default function AdminLayout() {
  const [me, setMe] = useState<AdminMe | null | undefined>(undefined)   // undefined = 확인 중
  const [error, setError] = useState<string | null>(null)
  const [menuOpen, setMenuOpen] = useState(false)   // 휴대폰: 왼쪽 메뉴 열기
  const location = useLocation()
  const navigate = useNavigate()

  const reload = useCallback(async () => {
    const m = await fetchAdminMe()
    setMe(m)
    return m
  }, [])

  useEffect(() => {
    fetchAdminMe().then(setMe, () => setError('서버에 연결하지 못했어요'))
  }, [location.pathname])

  if (error) return <div className="admin"><p className="form-error">{error}</p></div>
  if (me === undefined) return <div className="admin"><p className="admin-muted">확인 중…</p></div>

  const path = location.pathname
  if (!me && path !== '/admin/login') return <Navigate to="/admin/login" replace />
  if (me?.setup && path !== '/admin/setup') return <Navigate to="/admin/setup" replace />
  // 주문을 볼 수 있는 역할(최고 관리자·고객센터·물류센터)은 주문 대시보드부터, 나머지는 고객 화면부터
  const canOrders = !!me && ORDER_ROLES.includes(me.roleCode)
  const canProducts = !!me && PRODUCT_ROLES.includes(me.roleCode)
  const canInventory = !!me && INVENTORY_ROLES.includes(me.roleCode)
  const canPurchase = !!me && PURCHASE_VIEW_ROLES.includes(me.roleCode)
  const canBenefits = !!me && BENEFIT_ROLES.includes(me.roleCode)
  const canStats = !!me && STATS_ROLES.includes(me.roleCode)
  const canCustomers = !!me && CUSTOMER_ROLES.includes(me.roleCode)
  const home = canOrders ? '/admin/orders' : canProducts ? '/admin/products' : canStats ? '/admin/stats' : '/admin/customers'
  if (me && !me.setup && (path === '/admin/login' || path === '/admin/setup' || path === '/admin')) {
    return <Navigate to={home} replace />
  }

  const signOut = async () => {
    await adminLogout().catch(() => {})
    setMe(null)
    navigate('/admin/login', { replace: true })
  }

  // 왼쪽 메뉴: 카페24 관리자처럼 업무별로 묶어요 (역할에 따라 보이는 메뉴만)
  const groups: MenuGroup[] = me && !me.setup ? [
    { title: '주문', icon: 'order', show: canOrders, items: [
      ['/admin/orders', '주문 대시보드', true], ['/admin/orders/all', '전체 주문 조회'], ['/admin/payments', '결제 확인'],
      ['/admin/orders/prepare', '배송 준비중 관리'], ['/admin/orders/waiting', '배송 대기 관리'], ['/admin/orders/shipping', '배송 중 관리'],
      ['/admin/orders/shipping?tab=DELIVERED', '배송 완료 조회'],
    ] },
    { title: '취소·교환·반품·환불', icon: 'claim', show: canOrders, items: [
      ['/admin/claims', '취소 관리'], ['/admin/exchanges', '교환 관리'], ['/admin/returns', '반품 관리'], ['/admin/refunds', '환불 관리'],
    ] },
    { title: '상품', icon: 'product', show: canProducts || canInventory || canPurchase, items: [
      ...(canProducts ? [['/admin/products', '상품 목록'] as MenuItem, ['/admin/categories', '분류·옵션 관리'] as MenuItem] : []),
      ...(canInventory ? [['/admin/inventory', '재고 관리'] as MenuItem, ['/admin/inventory?view=SOLD_OUT', '품절 상품'] as MenuItem,
        ['/admin/inventory?view=LOW', '재고 부족(안전 재고)'] as MenuItem] : []),
      ...(canPurchase ? [['/admin/purchase-orders', '발주 관리'] as MenuItem, ['/admin/partners', '거래처 관리'] as MenuItem] : []),
    ] },
    { title: '프로모션', icon: 'promo', show: canBenefits, items: [
      ['/admin/promotions', '할인 행사'], ['/admin/coupons', '쿠폰 관리'],
      ...(me.roleCode !== 'FINANCE' ? [['/admin/reviews', '리뷰 관리'] as MenuItem] : []),
    ] },
    { title: '고객', icon: 'customer', show: true, items: [
      ...(canCustomers ? [['/admin/customers/overview', '고객 현황'] as MenuItem] : []),
      ['/admin/customers', '회원 정보 조회', true],
      ...(canCustomers ? [['/admin/customers/order-members', '주문 회원 조회'] as MenuItem] : []),
      ...(canStats ? [['/admin/stats?tab=buyers', '구매액 상위 회원'] as MenuItem] : []),
      ...(canBenefits ? [['/admin/points', '회원 적립금 관리'] as MenuItem] : []),
      ...(canCustomers ? [['/admin/customers/logins', '회원 접속 관리'] as MenuItem] : []),
      ...(WITHDRAWAL_ROLES.includes(me.roleCode) ? [['/admin/withdrawals', '탈퇴 회원 관리'] as MenuItem] : []),
    ] },
    { title: '통계', icon: 'stats', show: canStats, items: [
      ['/admin/stats', '통계 대시보드'], ['/admin/stats?tab=sales', '매출 분석'], ['/admin/stats?tab=products', '상품 분석'],
      ['/admin/stats?tab=carts', '장바구니 분석'],
    ] },
    { title: '운영 관리', icon: 'setting', show: me.superAdmin, items: [
      ['/admin/staff', '관리자 계정'], ['/admin/privacy-logs', '개인정보 열람 기록'], ['/admin/agents', 'AI 에이전트'],
    ] },
  ] : []
  const allLinks = groups.flatMap((g) => g.items.map((i) => i[0]))
  const sidebar = groups.some((g) => g.show)

  return (
    <div className={sidebar ? 'admin with-side' : 'admin'}>
      <header className="admin-head">
        {sidebar && (
          <button type="button" className="admin-menu-btn" aria-label="메뉴" aria-expanded={menuOpen} onClick={() => setMenuOpen((v) => !v)}>
            <Icon name="menu" />
          </button>
        )}
        <Link to={home} className="admin-logo">SLOW ARCHIVE <span>관리자</span></Link>
        {me && (
          <div className="admin-user">
            <a href="/" target="_blank" rel="noreferrer" className="admin-shop-link">쇼핑몰 보기 ↗</a>
            <span className="admin-who"><b>{me.name}</b> {me.roleName}</span>
            <button type="button" onClick={() => { signOut() }}>로그아웃</button>
          </div>
        )}
      </header>
      {sidebar && (
        <aside className={menuOpen ? 'admin-side open' : 'admin-side'}>
          <nav aria-label="관리자 메뉴">
            {groups.filter((g) => g.show && g.items.length).map((g) => (
              <div key={g.title} className="side-group">
                <p className="side-title"><Icon name={g.icon} />{g.title}</p>
                {g.items.map(([to, label, end]) => (
                  <NavLink key={to} to={to} end={end} onClick={() => setMenuOpen(false)}
                           className={({ isActive }) => (menuActive(to, isActive, location.pathname + location.search, allLinks) ? 'active' : '')}>{label}</NavLink>
                ))}
              </div>
            ))}
          </nav>
        </aside>
      )}
      {menuOpen && <div className="admin-side-dim" onClick={() => setMenuOpen(false)} aria-hidden="true" />}
      <div className="admin-body">
        {me && !me.setup && !me.allowedIp && (
          <p className="admin-warn">허용된 IP가 아닌 곳에서 접속했어요. 목록은 볼 수 있지만 개인정보 열람은 막혀요.</p>
        )}
        <main className="admin-main">
          <Outlet context={{ me, reload } satisfies AdminCtx} />
        </main>
      </div>
    </div>
  )
}

type MenuItem = [string, string, boolean?]
type MenuGroup = { title: string; icon: string; show: boolean; items: MenuItem[] }

// 메뉴 아이콘 (선 그림 SVG, 외부 파일 없이)
const ICONS: Record<string, string> = {
  menu: 'M4 6h16M4 12h16M4 18h16',
  order: 'M6 3h12l1 4H5zM5 7h14v13H5zM9 11h6',
  claim: 'M4 12a8 8 0 1 0 3-6.2M4 4v4h4',
  product: 'M12 3l8 4.5v9L12 21l-8-4.5v-9zM12 12l8-4.5M12 12v9M12 12L4 7.5',
  promo: 'M3 12l9-9h8v8l-9 9zM15.5 8.5h.01',
  customer: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4 21c1.5-4 4.5-6 8-6s6.5 2 8 6',
  stats: 'M4 20V10M10 20V4M16 20v-7M22 20H2',
  setting: 'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9l2.1 2.1M17 17l2.1 2.1M4.9 19.1L7 17M17 7l2.1-2.1',
}
function Icon({ name }: { name: string }) {
  return (
    <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d={ICONS[name]} />
    </svg>
  )
}

/** 메뉴 켜짐: "?tab=…"이 붙은 메뉴는 주소가 똑같을 때만, 그냥 메뉴는 같은 쪽의 "?…" 메뉴가 켜져 있으면 꺼요 */
function menuActive(to: string, navActive: boolean, current: string, all: string[]) {
  if (to.includes('?')) return current === to
  if (!navActive) return false
  return !all.some((o) => o.includes('?') && o.startsWith(to + '?') && current === o)
}
