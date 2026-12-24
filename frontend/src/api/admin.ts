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
  permissions: string[]  // 내 역할이 지금 가진 권한 코드 (DB 역할 권한, AD-39). 화면 버튼·메뉴는 이것으로 보여요
}

/** 이 권한이 있나 (서버도 같은 권한으로 다시 막아요) */
export const can = (me: AdminMe | null | undefined, permission: string) => !!me && (me.permissions ?? []).includes(permission)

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
  orders: number
  paidTotal: number
  point: number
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
/** 로그인 방식: OTP(앱) 또는 CODE(데모: 관리자 이메일 → 데모 메일함으로 온 인증번호). 관리자 이메일은 알려 주지 않아요 (2026-12-24 보안 점검) */
export type LoginOptions = { mode: 'OTP' | 'CODE' }
export type CodeIssued = { needed: boolean; expiresInSeconds: number }
let loginOptions: Promise<LoginOptions> | null = null
export const fetchLoginOptions = () => {
  loginOptions ??= getJson<LoginOptions>('/api/admin/login-options').catch((e) => { loginOptions = null; throw e })
  return loginOptions
}
export const requestLoginCode = (email: string, password: string) => postJson<CodeIssued>('/api/admin/login/code', { email, password })
export const requestReverifyCode = () => postJson<CodeIssued>('/api/admin/reverify/code', {})
export const adminLogout = () => postJson<void>('/api/admin/logout', {})
export const fetchSetupInfo = () => getJson<SetupInfo>('/api/admin/setup')
export const completeSetup = (newPassword: string, otp: string, agreePledge: boolean) =>
  postJson<void>('/api/admin/setup', { newPassword, otp, agreePledge })
export type CustomerFilter = { q?: string; status?: string; loginType?: string; joinedFrom?: string; joinedTo?: string; sort?: string }
const qs = (o: Record<string, string | number | undefined | null>) =>
  Object.entries(o).filter(([, v]) => v !== undefined && v !== null && v !== '').map(([k, v]) => `${k}=${encodeURIComponent(String(v))}`).join('&')
export const searchCustomers = (q: string, page: number, f: CustomerFilter = {}) =>
  getJson<Page<CustomerRow>>(`/api/admin/customers?${qs({ ...f, q, page })}`)

// 고객 현황 · 주문 회원 조회 · 회원 접속 기록 (카페24 고객 관리 참고)
export type MemberOverview = {
  todayJoined: number; todayVisited: number; todayWithdrawn: number; monthJoined: number; monthVisited: number; monthWithdrawn: number
  total: number; active: number; suspended: number; withdrawRequested: number
  recent: { memberId: number; name: string | null; email: string | null; loginTypes: string | null; joinedAt: string }[]
}
export type OrderMemberRow = {
  memberId: number; name: string | null; email: string | null; status: string; lastOrderAt: string; lastOrderNo: string
  orders: number; paid: number; refunded: number; methods: string | null
}
export type LoginRow = { sessionId: number; memberId: number; name: string | null; email: string | null; loginType: string | null; ipMasked: string | null; at: string; status: string; remember: boolean }
export const fetchMemberOverview = () => getJson<MemberOverview>('/api/admin/members/overview')
export const fetchOrderMembers = (q: Record<string, string | number | undefined>) => getJson<Page<OrderMemberRow>>(`/api/admin/members/order-members?${qs(q)}`)
export const fetchMemberLogins = (q: Record<string, string | number | undefined>) => getJson<Page<LoginRow>>(`/api/admin/members/logins?${qs(q)}`)

// 환불 관리 · 결제 취소 조회
export type RefundRow = {
  refundNo: string; orderNo: string; ordererName: string | null; refundType: string; status: string; amount: number; pgCanceled: number
  method: string; bankName: string | null; accountMasked: string | null; dueDate: string | null; delayDays: number
  createdAt: string; completedAt: string | null; claimNo: string | null
}
export type RefundPage = { page: Page<RefundRow>; counts: { all: number; before: number; done: number; transfer: number; canceled: number } }
export type CancelRow = {
  paidAt: string | null; canceledAt: string; orderNo: string; ordererName: string | null; paymentKeyMasked: string | null; method: string | null
  amount: number; reasonType: string; reason: string | null; status: string; requestedBy: string; refundNo: string | null
}
export const fetchRefunds = (q: Record<string, string | number | undefined>) => getJson<RefundPage>(`/api/admin/refunds?${qs(q)}`)
export const fetchPaymentCancels = (q: Record<string, string | number | undefined>) => getJson<Page<CancelRow>>(`/api/admin/payment-cancels?${qs(q)}`)
export { qs }
export const viewPrivacy = (memberId: number, reasonType: string, reasonDetail: string, otp: string) =>
  postJson<PrivacyView>(`/api/admin/customers/${memberId}/privacy`, { reasonType, reasonDetail, otp: otp || null })
export const fetchAccessLogs = (page: number) => getJson<Page<AccessLogRow>>(`/api/admin/privacy-logs?page=${page}`)
