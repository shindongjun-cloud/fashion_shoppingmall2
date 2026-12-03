import { useCallback, useEffect, useState } from 'react'
import { Link, NavLink, Navigate, Outlet, useLocation, useNavigate } from 'react-router'
import { adminLogout, fetchAdminMe, type AdminMe } from '../api/admin'
import type { AdminCtx } from './useAdmin'

// 관리자 화면 공통 틀: 쇼핑몰 메뉴 없이 관리자 메뉴만.
// - 로그인 안 했으면 → /admin/login
// - 첫 설정 전(임시 비밀번호)이면 → /admin/setup 만 쓸 수 있어요 (AD-73)

export default function AdminLayout() {
  const [me, setMe] = useState<AdminMe | null | undefined>(undefined)   // undefined = 확인 중
  const [error, setError] = useState<string | null>(null)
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
  if (me && !me.setup && (path === '/admin/login' || path === '/admin/setup' || path === '/admin')) {
    return <Navigate to="/admin/customers" replace />
  }

  const signOut = async () => {
    await adminLogout().catch(() => {})
    setMe(null)
    navigate('/admin/login', { replace: true })
  }

  return (
    <div className="admin">
      <header className="admin-head">
        <Link to="/admin/customers" className="admin-logo">MEN'S DAILY 관리자</Link>
        {me && !me.setup && (
          <nav className="admin-nav">
            <NavLink to="/admin/customers">고객</NavLink>
            {me.superAdmin && <NavLink to="/admin/privacy-logs">개인정보 열람 기록</NavLink>}
          </nav>
        )}
        {me && (
          <div className="admin-user">
            <span>{me.name} · {me.roleName}</span>
            <button type="button" onClick={() => { signOut() }}>로그아웃</button>
          </div>
        )}
      </header>
      {me && !me.setup && !me.allowedIp && (
        <p className="admin-warn">허용된 IP가 아닌 곳에서 접속했어요. 목록은 볼 수 있지만 개인정보 열람은 막혀요.</p>
      )}
      <main className="admin-main">
        <Outlet context={{ me, reload } satisfies AdminCtx} />
      </main>
    </div>
  )
}
