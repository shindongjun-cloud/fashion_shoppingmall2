// 관리자 API (backend/.../admin/). 쿠키 shop_admin_session은 회원 쿠키와 따로예요.
import { ApiError, postJson } from './auth'

export type AdminMe = {
  adminId: number
  email: string
  name: string
  roleCode: string
  roleName: string
  superAdmin: boolean
  setup: boolean       // true = 첫 설정(비밀번호 변경·OTP·서약) 전
  allowedIp: boolean   // 허용 IP에서 로그인했나 (아니면 개인정보 열람 불가)
}

export type SetupInfo = { email: string; otpSecret: string; otpauthUri: string; pledgeTitle: string; pledgeContent: string }

export type Page<T> = { items: T[]; page: number; pageSize: number; total: number; totalPages: number }

export type CustomerRow = {
  memberId: number
  nameMasked: string
  emailMasked: string
  phoneMasked: string
  status: string
  statusName: string | null
  joinedAt: string
  loginTypes: string | null
  privacyStatus: string
}

export type PrivacyView = { memberId: number; name: string; birthDate: string; phone: string; email: string; accessId: number }

export type AccessLogRow = {
  accessId: number
  accessedAt: string
  adminName: string
  adminEmail: string
  targetCustomerId: number | null
  targetRef: string
  fields: string
  reason: string | null
  reasonDetail: string | null
  ipMasked: string | null
}

/** 로그인 안 했으면 null */
export async function fetchAdminMe(): Promise<AdminMe | null> {
  const res = await fetch('/api/admin/me')
  if (res.status === 401) return null
  if (!res.ok) throw new Error(`서버 응답 ${res.status}`)
  return res.json()
}

export async function getJson<T>(url: string): Promise<T> {
  const res = await fetch(url)
  const data = await res.json().catch(() => null)
  if (res.status === 401) throw new ApiError(['로그인이 끝났어요. 다시 로그인해 주세요'])
  if (!res.ok) throw new ApiError(data?.problems ?? [`서버 응답 ${res.status}`])
  return data as T
}

export const adminLogin = (email: string, password: string, otp: string) =>
  postJson<{ stage: 'DONE' | 'SETUP' }>('/api/admin/login', { email, password, otp })
export const adminLogout = () => postJson<void>('/api/admin/logout', {})
export const fetchSetupInfo = () => getJson<SetupInfo>('/api/admin/setup')
export const completeSetup = (newPassword: string, otp: string, agreePledge: boolean) =>
  postJson<void>('/api/admin/setup', { newPassword, otp, agreePledge })
export const searchCustomers = (q: string, page: number) =>
  getJson<Page<CustomerRow>>(`/api/admin/customers?q=${encodeURIComponent(q)}&page=${page}`)
export const viewPrivacy = (memberId: number, reasonType: string, reasonDetail: string, otp: string) =>
  postJson<PrivacyView>(`/api/admin/customers/${memberId}/privacy`, { reasonType, reasonDetail, otp: otp || null })
export const fetchAccessLogs = (page: number) => getJson<Page<AccessLogRow>>(`/api/admin/privacy-logs?page=${page}`)
