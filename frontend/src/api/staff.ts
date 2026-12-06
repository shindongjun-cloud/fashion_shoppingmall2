import { postJson } from './auth'
import { getJson } from './admin'

export type StaffRow = {
  adminId: number; email: string; name: string; department: string | null; roleName: string | null; superAdmin: boolean
  status: 'REGISTERED' | 'ACTIVE' | 'LOCKED' | 'SUSPENDED' | 'LEFT'; failCount: number; lockedAt: string | null
  lastLoginAt: string | null; tempExpiresAt: string | null; me: boolean
}

export const STAFF_STATUS_LABEL: Record<string, string> = { REGISTERED: '첫 로그인 대기', ACTIVE: '사용', LOCKED: '잠금', SUSPENDED: '정지', LEFT: '퇴사' }

export const fetchStaff = () => getJson<StaffRow[]>('/api/admin/staff')
export const unlockStaff = (id: number, reason: string, otp: string) => postJson<void>(`/api/admin/staff/${id}/unlock`, { reason, otp: otp || null })
export const reissueStaff = (id: number, reason: string, otp: string) =>
  postJson<{ tempPassword: string; expiresAt: string }>(`/api/admin/staff/${id}/reissue`, { reason, otp: otp || null })
