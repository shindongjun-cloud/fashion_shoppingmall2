// 관리자 주문 관리 API (backend/.../order/AdminOrderController.java)
import { postJson } from './auth'
import { getJson, type Page } from './admin'

export type Dashboard = {
  toPrepare: number      // 배송 준비중 (보류 제외)
  onHold: number         // 배송 보류
  waiting: number        // 배송 대기 (출고 수)
  dueToday: number       // 오늘이 출고 기한
  overdue: number        // 출고 기한 넘김
  paymentUnknown: number // 결제 확인 필요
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
}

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
