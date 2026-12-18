import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react'
import { SESSION_EXPIRED_EVENT, fetchMe, logout, type Me } from '../api/auth'
import { AuthContext } from './AuthContext'

// 처음 열 때 한 번 "/api/me"로 로그인했는지 물어봐요
export default function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null | undefined>(undefined)

  useEffect(() => {
    const ctrl = new AbortController()
    fetchMe(ctrl.signal).then(setMe).catch(() => { if (!ctrl.signal.aborted) setMe(null) })
    return () => ctrl.abort()
  }, [])

  // 서버에서 로그인이 사라졌다는 응답(401)을 받으면 화면도 바로 로그아웃 상태로 (장바구니는 비회원 장바구니로 바뀌어요)
  useEffect(() => {
    const expired = () => setMe(null)
    window.addEventListener(SESSION_EXPIRED_EVENT, expired)
    return () => window.removeEventListener(SESSION_EXPIRED_EVENT, expired)
  }, [])

  const signOut = useCallback(async () => {
    await logout()
    setMe(null)
  }, [])

  const value = useMemo(() => ({ me, setMe, signOut }), [me, signOut])
  return <AuthContext value={value}>{children}</AuthContext>
}
