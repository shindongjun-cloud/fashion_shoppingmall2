// 혜택 API: 고객 내 적립금·쿠폰, 관리자 쿠폰·적립금 (backend/.../benefit/BenefitController.java)
import { postJson } from './auth'
import { getJson } from './admin'

export type MyBenefits = {
  balance: number; pending: number; expiringSoon: number
  ledger: { at: string; type: string; change: number; balanceAfter: number; reason: string | null; orderNo: string | null }[]
  coupons: { couponIssueId: number; name: string; condition: string; status: string; expiresAt: string }[]
  pointRate: number   // 주문당 적립금 사용 비율 상한 %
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
  /** 할인 행사 상품에도 쓰는가 (기본 아니오 = 행사 상품은 쿠폰 대상에서 빠짐) */
  saleItemAllowed: boolean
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
export const COUPON_EDIT_ROLES = 'coupon.edit'   // 권한 코드 (DB 역할 권한)
export const COUPON_ISSUE_ROLES = 'coupon.issue'   // 권한 코드 (DB 역할 권한)
export const POINT_EDIT_ROLES = 'point.grant'   // 권한 코드 (DB 역할 권한)
export const BENEFIT_VIEW_ROLES = 'benefit.view'   // 권한 코드 (DB 역할 권한)

export const fetchPolicies = () => getJson<PolicyRow[]>('/api/admin/coupons')
export const createPolicy = (f: PolicyForm) => postJson<{ code: string }>('/api/admin/coupons', f)
export const setPolicyStatus = (code: string, action: 'START' | 'PAUSE' | 'END') => postJson<void>(`/api/admin/coupons/${code}/status`, { action })
export const issueCoupon = (code: string, memberIds: number[], reason: string) =>
  postJson<{ issued: number; skipped: string[] }>(`/api/admin/coupons/${code}/issue`, { memberIds, reason })
export const fetchIssues = (code: string) => getJson<IssueRow[]>(`/api/admin/coupons/${code}/issues`)
export const revokeCoupon = (id: number, reason: string) => postJson<void>(`/api/admin/coupon-issues/${id}/revoke`, { reason })
export const fetchPointLedger = () => getJson<LedgerRow[]>('/api/admin/points')
export type PendingPointRow = { at: string; memberId: number; memberName: string | null; type: string; amount: number; reason: string | null; orderNo: string | null; status: string }
export type PointSearch = {
  summary: { availableIn: number; availableOut: number; availableNet: number; pendingIn: number; pendingCount: number }
  tab: 'AVAILABLE' | 'PENDING'; ledger: LedgerRow[]; pending: PendingPointRow[]; total: number; page: number; totalPages: number
}
export const searchPoints = (q: Record<string, string | number | undefined>) =>
  getJson<PointSearch>(`/api/admin/points/search?${Object.entries(q).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => `${k}=${encodeURIComponent(String(v))}`).join('&')}`)
export const fetchMemberPoints = (memberId: number) => getJson<MemberPoints>(`/api/admin/points/members/${memberId}`)
export const grantPoints = (memberId: number, amount: number, type: string, reason: string) =>
  postJson<void>(`/api/admin/points/members/${memberId}/grant`, { amount, type, reason })
export const deductPoints = (memberId: number, amount: number, reason: string) =>
  postJson<void>(`/api/admin/points/members/${memberId}/deduct`, { amount, type: 'ADMIN', reason })

// ---------------------------------------------------------------- 관리자 할인 행사 (backend/.../benefit/PromotionController.java)
export type PromotionRow = {
  code: string; name: string; target: string; discount: string; startAt: string; endAt: string
  status: string; state: string; products: number; createdBy: string | null; approvedBy: string | null; displayText: string | null
}
export type PromotionProduct = {
  productCode: string; productName: string; categoryName: string; listPrice: number | null; salePrice: number | null
  status: string; addSource: string; excludedAt: string | null
}
export type PromotionDetail = {
  promotion: PromotionRow; discountType: string; discountValue: number; targetCustomerType: string
  endReasonType: string | null; endReason: string | null; needsApproval: boolean; products: PromotionProduct[]; orderItems: number
}
export type PromotionForm = {
  code: string | null; name: string; displayText: string | null; target: 'ALL' | 'MEMBER'; discountType: 'RATE' | 'AMOUNT'
  discountValue: number | null; startAt: string; endAt: string
}
export type PromotionAction = 'SUBMIT' | 'APPROVE' | 'REJECT' | 'CONFIRM' | 'CANCEL' | 'END'
export const PROMOTION_EDIT_ROLES = 'promotion.edit'   // 권한 코드 (DB 역할 권한)
export const END_REASONS = [
  { value: 'MISTAKE', label: '오입력 (이 가격의 결제 대기 주문을 취소해요)' },
  { value: 'QUALITY', label: '품질 문제' },
  { value: 'ETC', label: '기타' },
]
const enc = encodeURIComponent
export const fetchPromotions = () => getJson<PromotionRow[]>('/api/admin/promotions')
export const fetchPromotion = (code: string) => getJson<PromotionDetail>(`/api/admin/promotions/${enc(code)}`)
export const createPromotion = (f: PromotionForm) => postJson<{ code: string }>('/api/admin/promotions', f)
export const updatePromotion = (code: string, f: PromotionForm) => postJson<void>(`/api/admin/promotions/${enc(code)}/edit`, f)
export const addPromotionProducts = (code: string, body: { productCodes?: string[]; categoryCode?: string }) =>
  postJson<{ added: number; skipped: string[] }>(`/api/admin/promotions/${enc(code)}/products`, body)
export const removePromotionProduct = (code: string, productCode: string) =>
  postJson<void>(`/api/admin/promotions/${enc(code)}/products/${enc(productCode)}/remove`, {})
export const promotionAction = (code: string, action: PromotionAction, reasonType?: string, reason?: string) =>
  postJson<{ status: string; canceledOrders: number; skippedOrders: number }>(`/api/admin/promotions/${enc(code)}/status`, { action, reasonType, reason })
