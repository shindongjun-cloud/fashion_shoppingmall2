// 관리자 주문 관리 API (backend/.../order/AdminOrderController.java, AdminShippingController.java)
import { ApiError, csrfHeader, postJson } from './auth'
import { getJson, type Page } from './admin'

export type Dashboard = {
  toPrepare: number      // 배송 준비중 (보류 제외)
  onHold: number         // 배송 보류
  waiting: number        // 배송 대기 (출고 수)
  dueToday: number       // 오늘이 출고 기한
  overdue: number        // 출고 기한 넘김
  paymentUnknown: number // 결제 확인 필요
  shipping: number       // 배송 중 (집하 완료 ~ 배송 출발)
  deliveryIssue: number  // 점검 필요 배송 (미수령 신고·집하 지연·배송 정체)
}

export type PrepareRow = {
  orderNo: string
  orderedAt: string
  paidAt: string
  ordererName: string
  recipientName: string
  orderName: string
  quantity: number
  finalAmount: number
  shipDueDate: string | null
  holdReason: string | null
  holdAt: string | null
}

export type WaitingRow = {
  shipmentNo: string
  shipmentStatus: 'INSTRUCTED' | 'PICKING' | 'PACKED'
  round: 'AM' | 'PM' | null
  instructedAt: string
  orderNo: string
  paidAt: string
  ordererName: string
  recipientName: string
  orderName: string
  quantity: number
  finalAmount: number
  shipDueDate: string | null
  locationName: string
  deliveryNo: string | null
  trackingNo: string | null
  pickedCount: number
  boxSize: string | null
  addressChanged: boolean   // 송장 입력 뒤 배송지가 바뀜 → 송장 다시 출력
  shipmentType: 'NORMAL' | 'EXCHANGE' | 'RETURN_BOUNCE' | 'RESEND'
}

export type PickItem = {
  seq: number
  orderItemSeq: number
  productName: string
  colorName: string
  sizeName: string
  skuCode: string
  locationName: string
  pickedAt: string | null
  pickType: 'BARCODE' | 'MANUAL' | null
  manualReason: string | null
}

export type ShipmentWork = {
  shipmentNo: string
  status: 'INSTRUCTED' | 'PICKING' | 'PACKED' | 'SHIPPED' | 'CANCELED'
  orderNo: string
  deliveryNo: string | null
  deliveryStatus: string | null
  carrierName: string | null
  trackingNo: string | null
  boxSize: string | null
  hasPhoto: boolean
  packedAt: string | null
  addressChanged: boolean
  items: PickItem[]
}

export type PickResult = { seq: number; skuCode: string; picked: number; total: number }

export type ShippingRow = {
  deliveryNo: string
  deliveryStatus: 'WAITING' | 'PICKED_UP' | 'IN_TRANSIT' | 'OUT_FOR_DELIVERY' | 'DELIVERED' | 'LOST' | 'BOUNCED'
  pickedUpAt: string | null       // 점검 필요 탭의 집하 지연은 비어 있어요
  deliveredAt: string | null
  orderNo: string
  orderedAt: string
  ordererName: string
  recipientName: string
  carrierName: string | null
  trackingNo: string
  shipmentNo: string
  orderName: string
  quantity: number
  deliveredPlace: string | null
  autoConfirmAt: string | null   // 남은 배송 완료 물건의 자동 확정 예정
  confirmedCount: number          // 구매 확정된 물건 수
  notReceivedReportedAt: string | null   // 고객 "못 받았어요" 신고 시각
  issue: 'NOT_RECEIVED' | 'PICKUP_OVERDUE' | 'STALLED' | null
  issueMemo: string | null        // 처리 필요 배송 문제 메모 (신고 내용)
  hasPhoto: boolean               // 포장 사진 있음 (분쟁 증거, 출고 + 4개월 보관)
  photoDestroyedAt: string | null // 보관 기간이 지나 파기됨
  photoDeleteDueDate: string | null
  trackingRegisteredAt: string | null // 송장 입력 시각 (집하 지연 판단 기준)
  deliveryType: 'NORMAL' | 'EXCHANGE' | 'RETURN_BOUNCE' | 'RESEND'
}

/** 일반 배송이 아니면 줄에 붙는 표시 */
export const SHIP_TYPE_LABEL: Record<string, string> = { EXCHANGE: '교환품', RETURN_BOUNCE: '반송', RESEND: '재발송' }

export type BulkResult = { succeeded: string[]; failed: { key: string; message: string }[] }

/** 화면 주소의 검색 조건 그대로 (빈 값은 서버 기본값) */
export type OrderQuery = {
  from?: string
  to?: string
  keywordType?: string
  keyword?: string
  sort?: string
  page?: number
  size?: number
}

function qs(q: Record<string, string | number | undefined>) {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) if (v !== undefined && v !== '') p.set(k, String(v))
  return p.toString()
}

export const fetchDashboard = () => getJson<Dashboard>('/api/admin/orders/dashboard')
export const fetchPrepare = (tab: 'PREPARE' | 'HOLD', q: OrderQuery) =>
  getJson<Page<PrepareRow>>(`/api/admin/orders/prepare?${qs({ tab, ...q })}`)
export const fetchWaiting = (q: OrderQuery) => getJson<Page<WaitingRow>>(`/api/admin/orders/waiting?${qs({ ...q })}`)

export const instructOrders = (orderNos: string[]) => postJson<BulkResult>('/api/admin/orders/instruct', { orderNos })
export const holdOrders = (orderNos: string[], reason: string) => postJson<BulkResult>('/api/admin/orders/hold', { orderNos, reason })
export const releaseOrders = (orderNos: string[]) => postJson<BulkResult>('/api/admin/orders/release', { orderNos })
export const cancelShipments = (shipmentNos: string[], reason: string) =>
  postJson<BulkResult>('/api/admin/shipments/cancel', { shipmentNos, reason })

// ---------------------------------------------------------------- 배송중 처리 (피킹 → 포장 → 송장 → 집하 → 배송 완료)
const enc = encodeURIComponent

export const fetchShipmentWork = (shipmentNo: string) => getJson<ShipmentWork>(`/api/admin/shipments/${enc(shipmentNo)}`)
export const scanBarcode = (shipmentNo: string, barcode: string) =>
  postJson<PickResult>(`/api/admin/shipments/${enc(shipmentNo)}/scan`, { barcode })
export const manualPick = (shipmentNo: string, seq: number, reason: string) =>
  postJson<PickResult>(`/api/admin/shipments/${enc(shipmentNo)}/manual-pick`, { seq, reason })
export const repack = (shipmentNo: string, reason: string) => postJson<void>(`/api/admin/shipments/${enc(shipmentNo)}/repack`, { reason })
export const registerTracking = (shipmentNo: string, trackingNo: string) =>
  postJson<void>(`/api/admin/shipments/${enc(shipmentNo)}/tracking`, { trackingNo })
export const pickUp = (shipmentNos: string[]) => postJson<BulkResult>('/api/admin/shipments/pick-up', { shipmentNos })
export const deliver = (deliveryNos: string[], place: string, reason: string) =>
  postJson<BulkResult>('/api/admin/deliveries/deliver', { deliveryNos, place: place || null, reason })
export const fetchShipping = (tab: 'SHIPPING' | 'DELIVERED' | 'ISSUE' | 'ACCIDENT', q: OrderQuery) =>
  getJson<Page<ShippingRow>>(`/api/admin/orders/shipping?${qs({ tab, ...q })}`)
/** 포장 사진은 비공개라 관리자 로그인 쿠키로만 열려요 */
export const packingPhotoUrl = (shipmentNo: string) => `/api/admin/shipments/${enc(shipmentNo)}/photo`

/** 포장 완료: 상자 크기 + 사진 파일 (multipart) */
export async function packShipment(shipmentNo: string, boxSize: string, photo: File): Promise<void> {
  const form = new FormData()
  form.set('boxSize', boxSize)
  form.set('photo', photo)
  const res = await fetch(`/api/admin/shipments/${enc(shipmentNo)}/pack`, { method: 'POST', headers: await csrfHeader(), body: form })
  if (res.ok) return
  const data = await res.json().catch(() => null)
  throw new ApiError(data?.problems ?? [res.status === 413 ? '사진이 너무 커요(10MB까지)' : `서버 응답 ${res.status}`])
}

/** 미수령 신고 처리: 신고를 비우고(자동 확정 다시 진행) 처리 내용을 메모로 남겨요. 사유 필수 */
export const resolveNotReceived = (deliveryNo: string, reason: string) =>
  postJson<void>(`/api/admin/deliveries/${enc(deliveryNo)}/not-received/resolve`, { reason })

// ---------------------------------------------------------------- 배송 사고: 분실 → 재발송 / 분실 환불, 반송 (DeliveryAccidentController.java)
export type LostItem = { orderItemSeq: number; productName: string; option: string; skuCode: string; paymentAmount: number; freeStock: number }
export type Accident = {
  deliveryNo: string
  deliveryType: string
  status: string
  orderNo: string
  pendingLost: LostItem[]          // 아직 재발송·환불을 정하지 않은 분실 상품
  resendShipmentNo: string | null
  refundClaimNo: string | null
  bounceClaimNo: string | null
}
export type LostRefund = { claimNo: string; refundNo: string | null; amount: number; result: 'DONE' | 'FAILED' | 'UNKNOWN'; message: string }
export const BOUNCE_REASONS = [
  { value: 'REFUSED', label: '수취 거부' },
  { value: 'UNKNOWN_ADDRESS', label: '주소 불명' },
  { value: 'LONG_ABSENCE', label: '장기 부재' },
]
const accidentUrl = (deliveryNo: string, action: string) => `/api/admin/deliveries/${enc(deliveryNo)}/${action}`
export const fetchAccident = (deliveryNo: string) => getJson<Accident>(accidentUrl(deliveryNo, 'accident'))
export const markLost = (deliveryNo: string, reason: string) => postJson<void>(accidentUrl(deliveryNo, 'lost'), { reason })
export const resendLost = (deliveryNo: string, reason: string) =>
  postJson<{ shipmentNo: string }>(accidentUrl(deliveryNo, 'resend'), { reason })
export const refundLost = (deliveryNo: string, reason: string) => postJson<LostRefund>(accidentUrl(deliveryNo, 'lost-refund'), { reason })
export const markBounced = (deliveryNo: string, bounceReason: string, detail: string) =>
  postJson<{ claimNo: string }>(accidentUrl(deliveryNo, 'bounce'), { bounceReason, detail })

// ---------------------------------------------------------------- 결제 전액 취소 · 결제 확인 (AdminPaymentController.java)
export type CancelResult = {
  orderNo: string
  claimNo: string | null
  refundNo: string | null
  amount: number
  result: 'DONE' | 'FAILED' | 'UNKNOWN'
  message: string | null
}
export type PendingPayment = {
  orderNo: string
  pgOrderNo: string
  status: string
  amount: number
  since: string | null
  lastCheckedAt: string | null
  ordererName: string
}
export type PendingCancel = {
  orderNo: string
  cancelSeq: number
  paymentId: number
  status: 'UNKNOWN' | 'FAILED' | 'REQUESTED'
  amount: number
  reason: string
  failCode: string | null
  failMessage: string | null
  retryCount: number
  requestedAt: string
  refundNo: string | null
  refundStatus: string | null   // FAILED면 직접 송금으로 바꿀 수 있어요
}
export type PaymentIssues = { payments: PendingPayment[]; cancels: PendingCancel[] }

/** 결제 취소·결제 확인 처리 권한 (서버 AdminPermissions.PAYMENT_CANCEL) */
export const CANCEL_ROLES = 'payment.cancel'   // 권한 코드 (DB 역할 권한)
export const CANCEL_REASONS = [
  { value: 'CUSTOMER_CANCEL', label: '고객 요청으로 취소' },
  { value: 'SELLER_CANCEL', label: '판매자 사정으로 취소(재고·상품 문제)' },
]
export const cancelPayment = (orderNo: string, reasonCode: string, reason: string) =>
  postJson<CancelResult>(`/api/admin/orders/${enc(orderNo)}/cancel-payment`, { reasonCode, reason })
export const fetchPaymentIssues = () => getJson<PaymentIssues>('/api/admin/payments/issues')
export const recheckPayment = (pgOrderNo: string) => postJson<{ status: string }>(`/api/admin/payments/${enc(pgOrderNo)}/recheck`, {})
export const retryCancel = (paymentId: number, cancelSeq: number) =>
  postJson<CancelResult>(`/api/admin/payment-cancels/${paymentId}/${cancelSeq}/retry`, {})

// ---------------------------------------------------------------- 취소·환불 목록 (AdminClaimService.java)
export type ClaimRow = {
  claimNo: string
  claimType: string           // PAID_CANCEL (결제 후 취소). 반품·교환은 다음 단계
  claimStatus: string
  requestedAt: string
  requesterType: string       // ADMIN_PROXY = 관리자 대리 접수
  requesterName: string | null
  channelType: string
  reasonName: string | null
  detail: string | null
  orderNo: string
  itemCount: number
  refundNo: string | null
  refundStatus: string | null
  refundAmount: number | null
  refundCompletedAt: string | null
}
export const fetchClaims = (q: OrderQuery) =>
  getJson<Page<ClaimRow>>(`/api/admin/claims?${qs({ from: q.from, to: q.to, keyword: q.keyword, page: q.page, size: q.size })}`)

// ---------------------------------------------------------------- 전체 주문 조회 (AdminOrderQueryController.java)
export type AllOrderRow = {
  orderNo: string
  orderedAt: string
  paidAt: string | null
  ordererName: string
  orderName: string
  itemsTotal: number
  finalAmount: number
  paymentMethod: string | null
  paymentStatus: string | null
  orderStatus: string
  notShipped: number
  shipping: number
  delivered: number
  confirmed: number
  canceled: number
  exchanged: number
  returned: number
  openClaims: number
  openMemos: number
}

export type AdminOrderDetail = {
  orderNo: string
  status: string
  orderedAt: string
  paidAt: string | null
  ordererName: string
  ordererPhone: string
  recipientName: string | null
  recipientPhone: string | null
  zipCode: string | null
  itemsTotal: number
  couponDiscount: number
  pointUsed: number
  shippingFee: number
  surchargeFee: number
  shippingDiscount: number
  finalAmount: number
  items: { seq: number; productCode: string; productName: string; colorName: string; sizeName: string; skuCode: string; imageUrl: string | null;
    listPrice: number; salePrice: number; couponAmount: number; pointAmount: number; paymentAmount: number; status: string;
    shipDueDate: string | null; deliveredAt: string | null; autoConfirmAt: string | null }[]
  payments: { pgOrderNo: string; method: string; status: string; requestAmount: number; canceledTotal: number; cancelable: number;
    approvedAt: string | null; failMessage: string | null }[]
  refunds: { refundNo: string; type: string; status: string; total: number; createdAt: string; completedAt: string | null }[]
  shipments: { shipmentNo: string; type: string; status: string; instructedAt: string; shippedAt: string | null; deliveryNo: string | null;
    deliveryStatus: string | null; trackingNo: string | null; deliveredAt: string | null }[]
  claims: import('./claim').ClaimInfo[]
  memos: { seq: number; type: string; channel: string; content: string | null; writer: string; status: string; createdAt: string;
    processor: string | null; processedAt: string | null }[]
  history: { at: string; seq: number; before: string | null; after: string; reasonType: string | null; reason: string | null; by: string }[]
}

export const fetchAllOrders = (status: string, q: OrderQuery) => getJson<Page<AllOrderRow>>(`/api/admin/orders/all?${qs({ status, ...q })}`)
export const fetchAdminOrderDetail = (orderNo: string) => getJson<AdminOrderDetail>(`/api/admin/orders/detail/${enc(orderNo)}`)
export const addOrderMemo = (orderNo: string, type: string, channel: string, content: string) =>
  postJson<void>(`/api/admin/orders/detail/${enc(orderNo)}/memos`, { type, channel, content })
export const doneOrderMemo = (orderNo: string, seq: number) => postJson<void>(`/api/admin/orders/detail/${enc(orderNo)}/memos/${seq}/done`, {})
export const MEMO_TYPE_LABEL: Record<string, string> = {
  INQUIRY: '고객 문의', COMPLAINT: '불만·분쟁', DELIVERY_ISSUE: '배송 문제', FRAUD_SUSPECT: '부정 주문 의심', ETC: '기타',
  SHIP_HOLD: '출고 보류', CLAIM_REFUND: '클레임·환불', SOLD_OUT_AFTER_SALE: '판매 후 품절',
}
export const CHANNEL_LABEL: Record<string, string> = { NONE: '해당 없음', PHONE: '전화', CHAT: '채팅', EMAIL: '이메일', QNA: '1:1 문의' }

// 매일 대사(PM-34·78)와 토스 웹훅 현황
export type ReconcileDiff = { paymentId: number; pgOrderNo: string | null; orderNo: string | null; ourStatus: string | null; pgStatus: string | null;
  expectedBalance: number; pgBalance: number | null; kind: 'MISMATCH' | 'PG_MISSING' | 'PG_PAID_OURS_NOT' | 'ERROR'; note: string; fresh: boolean }
export type ReconcileReport = { startedAt: string; finishedAt: string; checked: number; fixed: number; noResponse: number; diffs: ReconcileDiff[] }
export type ReconcileStatus = { last: ReconcileReport | null; webhooksToday: number; webhooksWaiting: number; webhooksFailed: number }
export const fetchReconcile = () => getJson<ReconcileStatus>('/api/admin/payments/reconcile')
export const runReconcile = () => postJson<ReconcileReport>('/api/admin/payments/reconcile/run', {})

// ---------------------------------------------------------------- 직접 송금·추가 환불·판매 후 품절·신청 없는 반품
// (RefundTransferController.java, RefundExtrasController.java)
export type TransferRow = {
  refundNo: string
  orderNo: string
  refundType: 'CLAIM_REFUND' | 'ADDITIONAL' | 'DELAY_COMPENSATION'
  originalRefundNo: string | null
  amount: number
  status: string                // ACCOUNT_WAIT / EXECUTE_WAIT / EXECUTING / COMPLETED
  requestedAt: string | null
  requestCount: number
  bank: string | null
  accountMasked: string | null
  holderResult: string | null   // MATCHED / MISMATCHED
  approvedBy: string | null
  executedBy: string | null
  referenceNo: string | null
  transferredAt: string | null
  dueDate: string | null
  delayDays: number
}
export const fetchTransfers = () => getJson<TransferRow[]>('/api/admin/refund-transfers')
export const approveTransfer = (refundNo: string) => postJson<{ message: string }>(`/api/admin/refund-transfers/${enc(refundNo)}/approve`, {})
export const executeTransfer = (refundNo: string, referenceNo: string) =>
  postJson<{ message: string }>(`/api/admin/refund-transfers/${enc(refundNo)}/execute`, { referenceNo })
export const convertToTransfer = (refundNo: string, reason: string) =>
  postJson<{ refundNo: string; message: string }>(`/api/admin/refund-transfers/${enc(refundNo)}/convert`, { reason })

export type AdditionalPending = { refundNo: string; orderNo: string; claimNo: string | null; originalRefundNo: string; amount: number;
  proposedBy: string | null; proposedAt: string; reason: string | null }
export const fetchAdditionalRefunds = () => getJson<AdditionalPending[]>('/api/admin/additional-refunds')
export const proposeAdditionalRefund = (claimNo: string, claimItemSeq: number, reasonCode: string, amount: number | null, memo: string) =>
  postJson<{ refundNo: string; message: string }>('/api/admin/additional-refunds', { claimNo, claimItemSeq, reasonCode, amount, memo })
export const approveAdditionalRefund = (refundNo: string) => postJson<CancelResult>(`/api/admin/additional-refunds/${enc(refundNo)}/approve`, {})
export const rejectAdditionalRefund = (refundNo: string, reason: string) =>
  postJson<{ message: string }>(`/api/admin/additional-refunds/${enc(refundNo)}/reject`, { reason })

export type SoldOutCandidate = { orderNo: string; orderItemSeq: number; paidAt: string | null; itemStatus: string }
export type SoldOutResult = { skuCode: string; requested: number; canceled: CancelResult[]; skipped: string[] }
export const previewSoldOut = (sku: string) => getJson<SoldOutCandidate[]>(`/api/admin/sold-out-cancel?sku=${enc(sku)}`)
export const runSoldOut = (skuCode: string, count: number, reason: string) =>
  postJson<SoldOutResult>('/api/admin/sold-out-cancel', { skuCode, count, reason })

export type Unrequested = { returnShipmentNo: string; carrier: string | null; trackingNo: string | null; receivedAt: string }
export const fetchUnrequested = () => getJson<Unrequested[]>('/api/admin/unrequested-returns')
export const registerUnrequested = (carrierCode: string, trackingNo: string) =>
  postJson<{ returnShipmentNo: string; message: string }>('/api/admin/unrequested-returns', { carrierCode, trackingNo })
export const linkUnrequested = (returnShipmentNo: string, orderNo: string, seqs: number[], memo: string) =>
  postJson<{ claimNo: string; message: string }>(`/api/admin/unrequested-returns/${enc(returnShipmentNo)}/link`, { orderNo, seqs, memo })

/** 직접 송금 권한 (서버 AdminPermissions, V41) */
export const TRANSFER_ROLES = 'refund.transfer'
export const TRANSFER_APPROVE_ROLES = 'refund.transfer_approve'
export const JUDGE_PERMISSION = 'claim.judge'
