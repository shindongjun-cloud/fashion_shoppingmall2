import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react'
import { fetchMe, logout, type Me } from '../api/auth'
import { AuthContext } from './AuthContext'

// 처음 열 때 한 번 "/api/me"로 로그인했는지 물어봐요
export default function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null | undefined>(undefined)

  useEffect(() => {
    const ctrl = new AbortController()
    fetchMe(ctrl.signal).then(setMe).catch(() => { if (!ctrl.signal.aborted) setMe(null) })
    return () => ctrl.abort()
  }, [])

  const signOut = useCallback(async () => {
    await logout()
    setMe(null)
  }, [])

  const value = useMemo(() => ({ me, setMe, signOut }), [me, signOut])
  return <AuthContext value={value}>{children}</AuthContext>
}
