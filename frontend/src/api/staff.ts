import { postJson } from './auth'
import { getJson } from './admin'

export type StaffRow = {
  adminId: number; email: string; name: string; department: string | null; roleName: string | null; superAdmin: boolean
  status: 'REGISTERED' | 'ACTIVE' | 'LOCKED' | 'SUSPENDED' | 'LEFT'; failCount: number; lockedAt: string | null
  lastLoginAt: string | null; tempExpiresAt: string | null; me: boolean
  /** 잠금이 저절로 풀리는 시각(30분 뒤). null이면 하루 3번째 잠금이라 최고 관리자만 풀 수 있어요 */
  autoUnlockAt: string | null
}

export const STAFF_STATUS_LABEL: Record<string, string> = { REGISTERED: '첫 로그인 대기', ACTIVE: '사용', LOCKED: '잠금', SUSPENDED: '정지', LEFT: '퇴사' }

export const fetchStaff = () => getJson<StaffRow[]>('/api/admin/staff')
export const unlockStaff = (id: number, reason: string, otp: string) => postJson<void>(`/api/admin/staff/${id}/unlock`, { reason, otp: otp || null })
export const reissueStaff = (id: number, reason: string, otp: string) =>
  postJson<{ tempPassword: string; expiresAt: string }>(`/api/admin/staff/${id}/reissue`, { reason, otp: otp || null })

// 역할 권한 (최고 관리자만). 바꾸면 새 버전 행이 들어가고 그 역할 관리자의 다음 요청부터 적용돼요
export type RoleInfo = { code: string; name: string; superAdmin: boolean; active: boolean; admins: number }
export type PermissionInfo = { code: string; name: string; group: string; approval: boolean; limitUnit: string; privacy: boolean; description: string | null }
export type RoleGrant = { role: string; permission: string; granted: boolean; limit: number | null; since: string; by: string | null }
export type RoleMatrix = { roles: RoleInfo[]; permissions: PermissionInfo[]; grants: RoleGrant[] }

export const PERMISSION_GROUP_LABEL: Record<string, string> = {
  PRODUCT: '상품', INVENTORY: '재고·발주', ORDER: '주문', DELIVERY: '배송', PAYMENT: '결제', REFUND: '반품·환불',
  BENEFIT: '혜택', CUSTOMER: '고객', ADMIN: '운영', AGENT: 'AI 에이전트',
}
export const LIMIT_UNIT_LABEL: Record<string, string> = { POINT: 'P', RATE: '%', COUNT: '개', AMOUNT: '원', NONE: '' }

export const fetchRoles = () => getJson<RoleMatrix>('/api/admin/roles')
export const changeGrant = (role: string, permission: string, granted: boolean, limit: number | null, reason: string, otp: string) =>
  postJson<void>(`/api/admin/roles/${role}/permissions/${permission}`, { granted, limit, reason, otp: otp || null })
export const changeRoleStatus = (role: string, active: boolean, reason: string, otp: string) =>
  postJson<void>(`/api/admin/roles/${role}/status`, { active, reason, otp: otp || null })
