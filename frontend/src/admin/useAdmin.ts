import { useOutletContext } from 'react-router'
import type { AdminMe } from '../api/admin'

// 관리자 틀(AdminLayout)이 아래 화면에 넘겨 주는 값
export type AdminCtx = { me: AdminMe | null; reload: () => Promise<AdminMe | null> }

export function useAdmin() {
  return useOutletContext<AdminCtx>()
}
