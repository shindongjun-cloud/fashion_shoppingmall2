import { createContext, useContext } from 'react'
import type { Me } from '../api/auth'

// 로그인 상태를 모든 화면이 같이 써요.
// me: undefined = 아직 확인 중, null = 로그인 안 함, Me = 로그인함
export type AuthState = {
  me: Me | null | undefined
  setMe: (me: Me | null) => void
  signOut: () => Promise<void>
}

export const AuthContext = createContext<AuthState>({ me: undefined, setMe: () => {}, signOut: async () => {} })

export const useAuth = () => useContext(AuthContext)
