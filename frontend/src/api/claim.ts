// 취소·교환·반품 API (backend/.../order/ClaimController.java)
// 고객: 신청 화면 정보 → 예상 환불 → 신청(사진 포함) → 철회 / 출고 전 취소
// 관리자: 반품·교환 관리(회수 → 도착 → 검수 → 판정 → 환불·교환 출고 → 거절 반송)
import { ApiError, csrfHeader, postJson } from './auth'
import { getJson, type Page } from './admin'
import type { CancelResult } from './adminOrder'

const enc = encodeURIComponent

// ================================================================ 고객

export type SkuOption = { skuId: number; colorName: string; sizeName: string; sameColor: boolean; available: number }

export type ClaimableItem = {
  seq: number
  productName: string
  colorName: string
  sizeName: string
  imageUrl: string | null
  paymentAmount: number
  status: string
  cancelable: boolean        // 출고 전 바로 취소
  returnable: boolean        // 반품·교환 신청 가능
  blocked: string | null     // 안 되는 이유
  deliveredAt: string | null
  customerDeadline: string | null   // 고객 사유 기한 (배송 완료 + 7일)
  sellerDeadline: string | null     // 판매자 사유 기한
  freeExchangeUsed: boolean
  exchangeOptions: SkuOption[]
}

export type ClaimReason = { code: string; name: string; sellerFault: boolean; photoRequired: boolean; exchangeAllowed: boolean }

export type ClaimForm = {
  orderNo: string
  items: ClaimableItem[]
  reasons: ClaimReason[]
  pickup: { name: string; phone: string; zipCode: string; address: string; detailAddress: string | null }
  returnFee: number
  baseShippingFee: number
  freeShippingThreshold: number
  blockedOrder: string | null
}

export type ClaimRequest = {
  type: 'RETURN' | 'EXCHANGE'
  items: { seq: number; exchangeSkuId?: number | null }[]
  reasonCode: string
  detail?: string
  factKnownDate?: string | null
  pickupPlace?: string
}

export type Quote = {
  productTotal: number
  deductionTotal: number
  shippingRefund: number
  total: number
  lines: { type: string; label: string; amount: number }[]
  note: string | null
}

export type ClaimLine = { seq: number; productName: string; option: string; action: string; status: string; exchangeOption: string | null; quotedAmount: number }

export type ClaimInfo = {
  claimNo: string
  claimType: string
  status: string
  requestedAt: string
  reasonName: string | null
  quotedRefund: number
  pickupStatus: string | null
  pickupTrackingNo: string | null
  canWithdraw: boolean
  lines: ClaimLine[]
}

export const fetchClaimForm = (orderNo: string) => getJson<ClaimForm>(`/api/orders/${enc(orderNo)}/claim-form`)
export const fetchQuote = (orderNo: string, req: ClaimRequest) => postJson<Quote>(`/api/orders/${enc(orderNo)}/claims/quote`, req)
export const fetchMyClaims = (orderNo: string) => getJson<ClaimInfo[]>(`/api/orders/${enc(orderNo)}/claims`)
export const withdrawClaim = (claimNo: string) => postJson<void>(`/api/claims/${enc(claimNo)}/withdraw`, {})
export const fetchCancelQuote = (orderNo: string, seqs: number[]) => postJson<Quote>(`/api/orders/${enc(orderNo)}/cancel/quote`, { seqs })
export const cancelItems = (orderNo: string, seqs: number[], reason: string) =>
  postJson<CancelResult>(`/api/orders/${enc(orderNo)}/cancel`, { seqs, reason })

/** 교환·반품 신청: 신청 내용(JSON) + 사진(최대 5장) */
export async function requestClaim(orderNo: string, req: ClaimRequest, photos: File[]) {
  const form = new FormData()
  form.set('form', JSON.stringify(req))
  for (const p of photos) form.append('photos', p)
  const res = await fetch(`/api/orders/${enc(orderNo)}/claims`, { method: 'POST', headers: await csrfHeader(), body: form })
  const data = await res.json().catch(() => null)
  if (!res.ok) throw new ApiError(data?.problems ?? [res.status === 413 ? '사진이 너무 커요(10MB까지)' : `서버 응답 ${res.status}`])
  return data as { claimNo: string; returnShipmentNo: string; quotedRefund: number }
}

/** 클레임 상품 상태 (고객·관리자 공통 이름) */
export const CLAIM_ITEM_STATUS: Record<string, string> = {
  RECEIVED: '접수', CUSTOMER_CONFIRM_WAIT: '고객 확인 대기', PICKUP_WAIT: '회수 대기', NOT_ARRIVED: '미도착', ARRIVED: '도착',
  INSPECTING: '검수 완료', APPROVED: '승인', REJECTED: '거절', REFUNDED: '환불 완료', EXCHANGE_SHIPPED: '교환품 발송',
  EXCHANGED: '교환 완료', WITHDRAWN: '철회', SENT_BACK: '반송 완료',
}
export const CLAIM_STATUS: Record<string, string> = {
  RECEIVED: '접수', PROCESSING: '처리 중', COLLECTING: '회수 중', INSPECTING: '검수 중', COMPLETED: '완료', WITHDRAWN: '철회',
}
export const PICKUP_STATUS: Record<string, string> = {
  WAITING: '회수 접수 전', REGISTERED: '수거 접수', FAILED: '수거 실패', PICKED_UP: '수거 완료', IN_TRANSIT: '이동 중', ARRIVED: '도착', CANCELED: '취소',
}
export const PICKUP_PLACES = [
  { value: 'DOOR', label: '문 앞' },
  { value: 'SECURITY', label: '경비실' },
  { value: 'HAND_OVER', label: '직접 전달' },
]

// ================================================================ 관리자

export type ReturnStage = 'PICKUP' | 'COLLECTING' | 'INSPECT' | 'PROCESSING' | 'REJECTED' | 'DONE'
export const STAGES: { value: ReturnStage | 'ALL'; label: string }[] = [
  { value: 'ALL', label: '전체' },
  { value: 'PICKUP', label: '회수 대기' },
  { value: 'COLLECTING', label: '수거 완료(이동 중)' },
  { value: 'INSPECT', label: '도착·검수' },
  { value: 'PROCESSING', label: '승인 처리' },
  { value: 'REJECTED', label: '거절(반송)' },
  { value: 'DONE', label: '완료' },
]

export type ReturnRow = {
  claimNo: string
  action: 'RETURN' | 'EXCHANGE'
  stage: ReturnStage
  claimStatus: string
  requestedAt: string
  orderNo: string
  ordererName: string
  orderName: string
  itemCount: number
  reasonName: string | null
  sellerFault: boolean
  returnShipmentNo: string | null
  pickupStatus: string | null
  trackingNo: string | null
  arrivedAt: string | null
  quotedRefund: number
  refundNo: string | null
  refundStatus: string | null
  refundAmount: number | null
  itemStatuses: string | null   // "ARRIVED,INSPECTING"
  objectionDue: string | null
}

export type ReturnItem = {
  seq: number
  orderItemSeq: number
  productName: string
  option: string
  skuCode: string
  paymentAmount: number
  action: 'RETURN' | 'EXCHANGE'
  status: string
  requestReason: string
  confirmedReason: string | null
  confirmedReasonCode: string | null
  sellerFault: boolean
  exchangeOption: string | null
  freeExchange: boolean
  judgment: string | null
  judgedAt: string | null
  judgedBy: string | null
  inspectionResult: string | null
  inspectionMemo: string | null
  grade: string | null
  requestDeadline: string | null
  refundDueDate: string | null
  quotedAmount: number
  refundedAmount: number
}

export type RefundLine = { type: string; label: string; amount: number }

export type ReturnDetail = {
  claimNo: string
  claimType: string
  claimStatus: string
  stage: ReturnStage
  requestedAt: string
  requester: string
  channel: string
  detail: string | null
  quotedRefund: number
  orderNo: string
  ordererName: string
  returnShipmentNo: string | null
  pickupStatus: string | null
  pickupPlace: string | null
  trackingNo: string | null
  pickupRequestedDate: string | null
  registeredAt: string | null
  pickedUpAt: string | null
  arrivedAt: string | null
  pickupFailCount: number
  lastPickupFailReason: string | null
  pickupAddress: string | null
  returnReceiptNo: string | null
  exchangeShipmentNo: string | null
  bounceShipmentNo: string | null
  objectionDue: string | null
  items: ReturnItem[]
  attachments: { seq: number; claimItemSeq: number | null; type: string; fileName: string | null; uploadedBy: string; createdAt: string }[]
  refunds: { refundNo: string; status: string; total: number; completedAt: string | null; lines: RefundLine[] }[]
  preview: { productTotal: number; deductionTotal: number; shippingRefund: number; total: number; lines: RefundLine[] } | null
  history: { at: string; target: string; claimItemSeq: number | null; before: string | null; after: string | null; beforeReason: string | null;
    afterReason: string | null; reason: string | null; by: string }[]
}

export type ReturnQuery = { action: 'RETURN' | 'EXCHANGE'; stage?: string; from?: string; to?: string; keyword?: string; page?: number; size?: number }

function qs(q: Record<string, string | number | undefined>) {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) if (v !== undefined && v !== '') p.set(k, String(v))
  return p.toString()
}

export const fetchReturns = (q: ReturnQuery) => getJson<Page<ReturnRow>>(`/api/admin/returns?${qs(q)}`)
export const fetchReturnCounts = (action: string) => getJson<{ stage: ReturnStage; count: number }[]>(`/api/admin/returns/counts?action=${action}`)
export const fetchReturnDetail = (claimNo: string) => getJson<ReturnDetail>(`/api/admin/returns/${enc(claimNo)}`)
export const attachmentUrl = (claimNo: string, seq: number) => `/api/admin/returns/${enc(claimNo)}/attachments/${seq}`

const base = (claimNo: string) => `/api/admin/returns/${enc(claimNo)}`
export const registerPickup = (claimNo: string, trackingNo: string) => postJson<void>(`${base(claimNo)}/pickup`, { trackingNo })
export const pickupFailed = (claimNo: string, reason: string) => postJson<void>(`${base(claimNo)}/pickup-failed`, { reason })
export const markPickedUp = (claimNo: string) => postJson<void>(`${base(claimNo)}/picked-up`, {})
export const markArrived = (claimNo: string) => postJson<void>(`${base(claimNo)}/arrive`, {})
export const judgeItem = (claimNo: string, seq: number, decision: 'APPROVE' | 'REJECT', reasonCode: string, memo: string) =>
  postJson<void>(`${base(claimNo)}/items/${seq}/judge`, { decision, reasonCode: reasonCode || null, memo })
export const processClaim = (claimNo: string) =>
  postJson<{ claimNo: string; refundNo: string | null; refundAmount: number; refundResult: string | null; exchangeShipmentNo: string | null; message: string }>(
    `${base(claimNo)}/process`, {})
export const sendBack = (claimNo: string) => postJson<{ shipmentNo: string }>(`${base(claimNo)}/send-back`, {})
export const adminWithdraw = (claimNo: string, reason: string) => postJson<void>(`${base(claimNo)}/withdraw`, { reason })

/** 검수: 결과 + 메모 + 사진(선택) */
export async function inspectItem(claimNo: string, seq: number, result: string, memo: string, photo: File | null) {
  const form = new FormData()
  form.set('result', result)
  if (memo) form.set('memo', memo)
  if (photo) form.set('photo', photo)
  const res = await fetch(`${base(claimNo)}/items/${seq}/inspect`, { method: 'POST', headers: await csrfHeader(), body: form })
  if (res.ok) return
  const data = await res.json().catch(() => null)
  throw new ApiError(data?.problems ?? [`서버 응답 ${res.status}`])
}

export const INSPECTION_RESULTS = [
  { value: 'RESELLABLE', label: '재판매 가능 (정상 재고)' },
  { value: 'SELLER_DEFECT', label: '판매자 하자 (불량 재고, 메모 필수)' },
  { value: 'CUSTOMER_DAMAGE', label: '고객 훼손 (보류 재고, 메모 필수)' },
  { value: 'WRONG_ITEM', label: '다른 상품이 옴 (보류 재고)' },
  { value: 'NOT_OURS', label: '우리 상품 아님 (재고 아님)' },
]
export const INSPECTION_LABEL: Record<string, string> = Object.fromEntries(INSPECTION_RESULTS.map((r) => [r.value, r.label.split(' (')[0]]))
export const GRADE_LABEL: Record<string, string> = { NORMAL: '정상', INSPECTION: '검수 대기', DEFECT: '불량', HOLD: '보류' }
export const CONFIRM_REASONS = [
  { value: '', label: '신청 사유 그대로' },
  { value: 'SIZE_MISFIT', label: '사이즈가 맞지 않아요 (고객)' },
  { value: 'CHANGE_MIND', label: '단순 변심 (고객)' },
  { value: 'COLOR_DIFF', label: '색상이 생각과 달라요 (고객)' },
  { value: 'CUSTOMER_DAMAGE', label: '고객 훼손 확인 (고객)' },
  { value: 'DEFECT', label: '상품 불량 (판매자)' },
  { value: 'WRONG_DELIVERY', label: '오배송 (판매자)' },
  { value: 'INFO_MISMATCH', label: '상품 정보와 달라요 (판매자)' },
]
