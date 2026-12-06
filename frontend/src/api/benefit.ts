// 혜택 API: 고객 내 적립금·쿠폰, 관리자 쿠폰·적립금 (backend/.../benefit/BenefitController.java)
import { postJson } from './auth'
import { getJson } from './admin'

export type MyBenefits = {
  balance: number; pending: number; expiringSoon: number
  ledger: { at: string; type: string; change: number; balanceAfter: number; reason: string | null; orderNo: string | null }[]
  coupons: { couponIssueId: number; name: string; condition: string; status: string; expiresAt: string }[]
}
export const COUPON_STATUS_LABEL: Record<string, string> = {
  AVAILABLE: '사용 가능', RESERVED: '결제 대기 주문에 사용 중', USED: '사용함', EXPIRED: '기간 만료', VOIDED_WITHDRAW: '소멸', REVOKED: '회수됨',
}
export const fetchMyBenefits = () => getJson<MyBenefits>('/api/me/benefits')

// ---------------------------------------------------------------- 관리자
export type PolicyRow = {
  code: string; name: string; purpose: string; condition: string; validity: string; target: string; status: string
  issueStartAt: string | null; issueEndAt: string | null; issued: number; available: number; used: number; createdAt: string
}
export type PolicyForm = {
  name: string; purpose: string; discountType: string; discountValue: number | null; maxDiscount: number | null; minOrder: number
  firstPurchaseOnly: boolean; validDays: number | null; validFrom: string | null; validTo: string | null
  targets: { exclude: boolean; type: string; key: string; includeChildren: boolean }[]; displayText: string | null
  /** ORDER(주문 금액 할인) 또는 SHIPPING(배송비 쿠폰: 무료·정액) */
  kind: string
}
export type IssueRow = {
  couponIssueId: number; memberId: number; memberName: string | null; channel: string; round: string; status: string
  issuedAt: string; expiresAt: string; reason: string | null; orderNo: string | null
}
export type LedgerRow = { at: string; memberId: number; memberName: string | null; type: string; change: number; balanceAfter: number; reason: string | null; orderNo: string | null; by: string | null }
export type MemberPoints = {
  memberId: number; memberName: string | null; memberStatus: string; balance: number; pending: number
  earnings: { id: number; type: string; amount: number; remaining: number; status: string; confirmedAt: string | null; expiresAt: string | null; reason: string | null; orderNo: string | null }[]
  ledger: LedgerRow[]
}
export const POLICY_STATUS_LABEL: Record<string, string> = { DRAFT: '작성 중', ISSUING: '발급 중', PAUSED: '일시 중지', ENDED: '종료' }
export const PURPOSES = [
  { value: 'COMPENSATION', label: '보상 (제한 없음, 고객센터 지급)' },
  { value: 'SIGNUP', label: '가입 (평생 1회, 가입 때 자동)' },
  { value: 'BIRTHDAY', label: '생일 (연 1회)' },
  { value: 'REGULAR', label: '회원 정기 (월 1회)' },
]
export const COUPON_EDIT_ROLES = ['SUPER', 'MARKETING']
export const COUPON_ISSUE_ROLES = ['SUPER', 'MARKETING', 'CS']
export const POINT_EDIT_ROLES = ['SUPER', 'CS']
export const BENEFIT_VIEW_ROLES = ['SUPER', 'MARKETING', 'CS', 'FINANCE']

export const fetchPolicies = () => getJson<PolicyRow[]>('/api/admin/coupons')
export const createPolicy = (f: PolicyForm) => postJson<{ code: string }>('/api/admin/coupons', f)
export const setPolicyStatus = (code: string, action: 'START' | 'PAUSE' | 'END') => postJson<void>(`/api/admin/coupons/${code}/status`, { action })
export const issueCoupon = (code: string, memberIds: number[], reason: string) =>
  postJson<{ issued: number; skipped: string[] }>(`/api/admin/coupons/${code}/issue`, { memberIds, reason })
export const fetchIssues = (code: string) => getJson<IssueRow[]>(`/api/admin/coupons/${code}/issues`)
export const revokeCoupon = (id: number, reason: string) => postJson<void>(`/api/admin/coupon-issues/${id}/revoke`, { reason })
export const fetchPointLedger = () => getJson<LedgerRow[]>('/api/admin/points')
export const fetchMemberPoints = (memberId: number) => getJson<MemberPoints>(`/api/admin/points/members/${memberId}`)
export const grantPoints = (memberId: number, amount: number, type: string, reason: string) =>
  postJson<void>(`/api/admin/points/members/${memberId}/grant`, { amount, type, reason })
export const deductPoints = (memberId: number, amount: number, reason: string) =>
  postJson<void>(`/api/admin/points/members/${memberId}/deduct`, { amount, type: 'ADMIN', reason })
