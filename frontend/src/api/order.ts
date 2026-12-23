// 주문·결제 API (backend/.../order/OrderController.java, payment/PaymentController.java)
// 금액은 언제나 서버가 계산해요. 화면은 "내가 본 금액"을 보내서 그 사이 바뀌지 않았는지만 확인받아요.
import { ApiError, customerSessionExpired, postJson } from './auth'
import type { CartLine } from './cart'

export type ShippingQuote = {
  zoneType: 'NONE' | 'JEJU' | 'REMOTE' | 'UNAVAILABLE'
  zoneName: string | null
  baseFee: number
  surchargeFee: number
  available: boolean
  freeThreshold: number
}

export type AddressOption = {
  addressSeq: number
  alias: string | null
  recipientName: string
  recipientPhone: string
  zipCode: string
  roadAddress: string
  detailAddress: string
  deliveryRequest: string | null
  isDefault: boolean
  shipping: ShippingQuote
}

export type Checkout = {
  lines: CartLine[]
  itemsTotal: number
  itemCount: number
  addresses: AddressOption[]
  purchaseTerms: { termsId: number; title: string; content: string }
  problems: string[]
  ordererName: string
  ordererPhone: string
  ordererEmail: string
  pgCustomerKey: string
  benefits: CheckoutBenefits
}

// 주문서에서 쓸 수 있는 쿠폰·적립금 (backend BenefitService.forCheckout)
export type CouponOption = { couponIssueId: number; name: string; condition: string; discount: number; expiresAt: string; usable: boolean; reason: string | null }
export type CheckoutBenefits = { coupons: CouponOption[]; shippingCoupons: CouponOption[]; pointBalance: number; pointMax: number; pointRate: number; pointNote: string | null }

export type CheckoutResponse = { checkout: Checkout; tossClientKey: string; paymentConfigProblem: string | null }

async function getJson<T>(url: string): Promise<T> {
  const res = await fetch(url)
  if (res.status === 401) { customerSessionExpired(url); throw new ApiError(['LOGIN']) }   // 화면은 로그인 화면으로 보내요
  if (res.status === 404) throw new ApiError(['주문을 찾을 수 없어요'])
  const data = await res.json().catch(() => null)
  if (!res.ok) throw new ApiError(data?.problems ?? [`서버 응답 ${res.status}`])
  return data as T
}

export const fetchCheckout = () => getJson<CheckoutResponse>('/api/checkout')

export type NewAddress = {
  alias: string
  recipientName: string
  recipientPhone: string
  zipCode: string
  roadAddress: string
  detailAddress: string
  deliveryRequest: string
  isDefault: boolean
}
export const addAddress = (a: NewAddress) => postJson<{ addressSeq: number }>('/api/me/addresses', a)

export type Created = { orderNo: string; amount: number; orderName: string; paymentExpiresAt: string }
export const createOrder = (req: { requestKey: string; addressSeq: number; purchaseTermsId: number; purchaseAgreed: boolean; expectedAmount: number;
  couponIssueId: number | null; pointUse: number; shippingCouponIssueId: number | null; deliveryRequest: string }) =>
  postJson<Created>('/api/orders', req)

export type Started = { pgOrderNo: string; orderName: string; amount: number; customerKey: string }
export const startPayment = (orderNo: string, method: string, termsAgreed: boolean) =>
  postJson<Started>(`/api/orders/${encodeURIComponent(orderNo)}/payment`, { method, termsAgreed })

export type PaymentOutcome = { result: 'PAID' | 'PROCESSING' | 'FAILED'; orderNo: string | null; message: string | null }
export const confirmPayment = (paymentKey: string, orderId: string, amount: number) =>
  postJson<PaymentOutcome>('/api/payments/confirm', { paymentKey, orderId, amount })
export const failPayment = (orderId: string | null, code: string | null, message: string | null) =>
  postJson<PaymentOutcome>('/api/payments/fail', { orderId, code, message })
export const paymentStatus = (pgOrderNo: string) => getJson<PaymentOutcome>(`/api/payments/${encodeURIComponent(pgOrderNo)}/status`)

export type OrderListItem = { orderNo: string; status: 'PAID' | 'PAID_CANCELED' | 'PENDING' | 'CANCELED' | 'EXPIRED'; orderedAt: string; orderName: string; finalAmount: number; itemCount: number }
export const fetchOrders = () => getJson<OrderListItem[]>('/api/orders')
export type MyOrderSummary = { pending: number; preparing: number; shipping: number; delivered: number; canceled: number; exchanged: number; returned: number; totalOrders: number }
export const fetchMyOrderSummary = () => getJson<MyOrderSummary>('/api/me/order-summary')

export type OrderLine = {
  skuCode: string
  productCode: string
  productName: string
  colorName: string
  sizeName: string
  imageUrl: string | null
  price: number
  quantity: number
  lineTotal: number
  status: string
  autoConfirmAt: string | null   // 배송 완료된 물건의 자동 구매 확정 예정 일시
}

export type OrderDetail = {
  orderNo: string
  status: 'PENDING' | 'PAID' | 'PAID_CANCELED' | 'CANCELED' | 'EXPIRED'   // PAID_CANCELED = 결제 뒤 모두 취소(환불)
  orderedAt: string
  paymentExpiresAt: string
  paidAt: string | null
  itemsTotal: number
  shippingFee: number
  surchargeFee: number
  finalAmount: number
  lines: OrderLine[]
  recipientName: string
  recipientPhone: string
  zipCode: string
  roadAddress: string
  detailAddress: string
  deliveryRequest: string | null
  payment: { status: string; method: string; cardInfo: string | null; approvedAt: string | null; receiptUrl: string | null; failMessage: string | null } | null
  shipDueDate: string | null
  trackings: Tracking[]   // 집하된 배송만
  canConfirm: boolean     // 지금 구매 확정할 수 있는 물건이 있음
  refunds: Refund[]       // 결제 취소·반품 환불
  couponDiscount: number
  pointUsed: number
  shippingDiscount: number
}

export type Refund = { refundNo: string; amount: number; status: string; completedAt: string | null }
export const REFUND_STATUS_LABEL: Record<string, string> = {
  // 고객에게 보이는 이름. 실패·계좌 대기도 고객센터가 처리 중이라 "확인 중"
  CALCULATING: '환불 금액 계산 중', ACCOUNT_WAIT: '환불 계좌 확인 중', EXECUTE_WAIT: '환불 대기', EXECUTING: '환불 진행 중',
  COMPLETED: '환불 완료', FAILED: '환불 확인 중', PARTIAL_FAILED: '환불 확인 중', CANCELED: '환불 취소',
}

/** 택배 조회: 중간 경유지는 택배사 조회 화면에서 봐요 */
export type Tracking = {
  carrierName: string | null
  trackingNo: string
  status: string
  pickedUpAt: string
  deliveredAt: string | null
  url: string | null
  notReceivedReportedAt: string | null   // "못 받았어요" 신고 시각
  canReportNotReceived: boolean          // 집하 뒤 ~ 구매 확정 전, 이 배송에 신고한 적 없음 (배송마다 한 번)
  notReceivedResolved: boolean           // 신고했고 고객센터가 처리함
  steps: { status: string; at: string }[] // 배송 단계 (집하 완료 → 이동 중 → 배송 출발 → 배송 완료), 택배사가 알려 준 시각
}
export const TRACK_STEP_LABEL: Record<string, string> = {
  PICKED_UP: '집하 완료', IN_TRANSIT: '이동 중', OUT_FOR_DELIVERY: '배송 출발', DELIVERED: '배송 완료',
}
export const fetchOrder = (orderNo: string) => getJson<OrderDetail>(`/api/orders/${encodeURIComponent(orderNo)}`)
export const confirmOrder = (orderNo: string) =>
  postJson<{ confirmed: number }>(`/api/orders/${encodeURIComponent(orderNo)}/confirm`, {})
export const reportNotReceived = (orderNo: string, detail: string) =>
  postJson<void>(`/api/orders/${encodeURIComponent(orderNo)}/not-received`, { detail })
export const abandonOrder = (orderNo: string) => postJson<void>(`/api/orders/${encodeURIComponent(orderNo)}/abandon`, {})

export const ORDER_STATUS_LABEL: Record<string, string> = {
  PENDING: '결제 대기',
  PAID: '결제 완료',
  PAID_CANCELED: '결제 취소(환불)',
  CANCELED: '취소',
  EXPIRED: '결제 시간 초과',
}

export const ITEM_STATUS_LABEL: Record<string, string> = {
  AWAITING_PAYMENT: '결제 대기',
  PAID: '상품 준비 전',
  PREPARING: '상품 준비 중',
  SHIPPED: '배송 중',
  DELIVERED: '배송 완료',
  CONFIRMED: '구매 확정',
  CANCELED: '취소',
  RETURNED: '반품',
  EXCHANGED: '교환',
}

/** 2026-12-04T10:00:00 → 2026.12.04 10:00 (서버 시각은 한국 시각) */
export const formatDateTime = (s: string | null) => (s ? s.slice(0, 16).replace('T', ' ').replaceAll('-', '.') : '')

// ---------------------------------------------------------------- 비회원 주문 (backend/.../order/GuestOrderController.java)
// 주문하면 비회원 결제 세션(60분), 주문 조회하면 조회 세션(30분) 쿠키(shop_guest, HttpOnly)가 생겨요.
// 그 쿠키로 주문 상세·결제·취소·반품은 회원과 같은 API를 써요(자기 주문 1건만).

export type GuestCheckout = {
  lines: CartLine[]
  itemsTotal: number
  itemCount: number
  shipping: ShippingQuote
  purchaseTerms: { termsId: number; title: string; content: string }
  privacyTerms: { termsId: number; title: string; content: string }
  problems: string[]
}
export type GuestCheckoutResponse = { checkout: GuestCheckout; tossClientKey: string; paymentConfigProblem: string | null }
export const fetchGuestCheckout = (items: { skuCode: string; quantity: number; selected: boolean }[], zipCode: string) =>
  postJson<GuestCheckoutResponse>('/api/guest/checkout', { items, zipCode })

export type GuestOrderForm = {
  ordererName: string
  ordererPhone: string
  ordererEmail: string
  lookupPassword: string
  lookupPasswordConfirm: string
  recipientName: string
  recipientPhone: string
  zipCode: string
  roadAddress: string
  detailAddress: string
  deliveryRequest: string
}
export const createGuestOrder = (req: GuestOrderForm & {
  requestKey: string; items: { skuCode: string; quantity: number; selected: boolean }[]
  purchaseTermsId: number; purchaseAgreed: boolean; privacyTermsId: number; privacyAgreed: boolean; adultConfirmed: boolean; expectedAmount: number
}) => postJson<Created>('/api/guest/orders', req)

export const guestLookup = (orderNo: string, password: string) => postJson<{ orderNo: string }>('/api/guest/lookup', { orderNo, password })
export const guestLogout = () => postJson<void>('/api/guest/logout', {})

/** 결제창으로 가기 전에 적어 둬요: 결제가 끝나면 브라우저 장바구니에서 이 상품들을 빼요 */
export const GUEST_PAID_KEY = 'guest-order-skus'

/** 회원이 비회원 주문을 자기 계정으로 가져오기 (주문번호 + 조회 비밀번호). 주문 목록·상세·취소·반품을 회원 화면에서 해요 */
export const claimGuestOrder = (orderNo: string, password: string) => postJson<{ orderNo: string }>('/api/me/guest-orders/claim', { orderNo, password })
