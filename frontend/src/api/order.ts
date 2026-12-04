// 주문·결제 API (backend/.../order/OrderController.java, payment/PaymentController.java)
// 금액은 언제나 서버가 계산해요. 화면은 "내가 본 금액"을 보내서 그 사이 바뀌지 않았는지만 확인받아요.
import { ApiError, postJson } from './auth'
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
}

export type CheckoutResponse = { checkout: Checkout; tossClientKey: string; paymentConfigProblem: string | null }

async function getJson<T>(url: string): Promise<T> {
  const res = await fetch(url)
  if (res.status === 401) throw new ApiError(['LOGIN'])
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
export const createOrder = (req: { requestKey: string; addressSeq: number; purchaseTermsId: number; purchaseAgreed: boolean; expectedAmount: number }) =>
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

export type OrderListItem = { orderNo: string; status: 'PAID' | 'PENDING'; orderedAt: string; orderName: string; finalAmount: number; itemCount: number }
export const fetchOrders = () => getJson<OrderListItem[]>('/api/orders')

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
}

export type OrderDetail = {
  orderNo: string
  status: 'PENDING' | 'PAID' | 'CANCELED' | 'EXPIRED'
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
}
export const fetchOrder = (orderNo: string) => getJson<OrderDetail>(`/api/orders/${encodeURIComponent(orderNo)}`)
export const abandonOrder = (orderNo: string) => postJson<void>(`/api/orders/${encodeURIComponent(orderNo)}/abandon`, {})

export const ORDER_STATUS_LABEL: Record<string, string> = {
  PENDING: '결제 대기',
  PAID: '결제 완료',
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
