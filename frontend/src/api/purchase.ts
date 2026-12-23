// 거래처·발주·발주 입고 API (backend/.../purchase/AdminPurchaseController.java)
import { postJson } from './auth'
import { getJson } from './admin'

export type PartnerRow = {
  id: number; name: string; businessNo: string | null; phone: string | null; email: string | null; status: 'ACTIVE' | 'SUSPENDED'
  createdAt: string; openOrders: number; totalOrders: number
}
export type PartnerForm = { name: string; businessNo: string; phone: string; email: string }

export type PoStatus = 'DRAFT' | 'CONFIRMED' | 'PARTIAL_RECEIVED' | 'RECEIVED' | 'CLOSED' | 'CANCELED'
export type PoRow = {
  no: string; status: PoStatus; partnerName: string; orderedDate: string; itemCount: number; orderQty: number; receivedQty: number
  amount: number; nextExpected: string | null; createdAt: string; createdBy: string | null
}
export type PoItem = {
  seq: number; skuId: number; skuCode: string; productName: string; colorName: string; sizeName: string; orderQty: number; receivedQty: number
  unitPrice: number; expectedDate: string; dateChangeReason: string | null; status: 'WAITING' | 'PARTIAL_RECEIVED' | 'RECEIVED' | 'CLOSED'
}
export type PoReceipt = { no: string; confirmedAt: string; invoiceNo: string | null; memo: string | null; normal: number; defect: number; by: string | null; lines: string[] }
export type PoDetail = {
  no: string; status: PoStatus; partnerId: number; partnerName: string; partnerStatus: string; partnerPhone: string | null; partnerEmail: string | null
  locationId: number; locationName: string; orderedDate: string; confirmedAt: string | null; closeReason: string | null; memo: string | null
  createdAt: string; createdBy: string | null; items: PoItem[]; receipts: PoReceipt[]
}
export type PoItemForm = { skuId: number; quantity: number; unitPrice: number; expectedDate: string }
export type PoForm = { partnerId: number | null; locationId: number | null; memo: string; items: PoItemForm[] }
export type SkuSuggestion = {
  skuId: number; skuCode: string; productName: string; colorName: string; sizeName: string; listPrice: number; available: number
  sold30d: number; incoming: number; suggestedQty: number; suggestedUnitPrice: number
}

export const PO_STATUS: Record<PoStatus, string> = {
  DRAFT: '작성 중', CONFIRMED: '발주 확정', PARTIAL_RECEIVED: '부분 입고', RECEIVED: '입고 완료', CLOSED: '발주 마감', CANCELED: '발주 취소',
}
export const PO_ITEM_STATUS: Record<PoItem['status'], string> = { WAITING: '입고 대기', PARTIAL_RECEIVED: '부분 입고', RECEIVED: '입고 완료', CLOSED: '마감' }
/** 백엔드 PurchaseOrderService·PartnerService 역할과 같게 */
export const PURCHASE_VIEW_ROLES = 'partner.view'   // 권한 코드 (DB 역할 권한)
export const PURCHASE_ORDER_ROLES = 'purchase.order'   // 권한 코드 (DB 역할 권한)
export const PURCHASE_RECEIVE_ROLES = 'purchase.receive'   // 권한 코드 (DB 역할 권한)

const enc = encodeURIComponent
export const fetchPartners = () => getJson<PartnerRow[]>('/api/admin/partners')
export const createPartner = (f: PartnerForm) => postJson<{ id: number }>('/api/admin/partners', f)
export const updatePartner = (id: number, f: PartnerForm) => postJson<void>(`/api/admin/partners/${id}`, f)
export const setPartnerActive = (id: number, active: boolean) => postJson<void>(`/api/admin/partners/${id}/active`, { active })

export function fetchPurchaseOrders(q: { status?: string; from?: string; to?: string; keyword?: string }) {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) if (v) p.set(k, v)
  return getJson<PoRow[]>(`/api/admin/purchase-orders?${p}`)
}
export const fetchPurchaseOrder = (no: string) => getJson<PoDetail>(`/api/admin/purchase-orders/${enc(no)}`)
export const fetchSuggestions = (skuIds: number[]) => getJson<SkuSuggestion[]>(`/api/admin/purchase-orders/suggest?skus=${skuIds.join(',')}`)
export const createPurchaseOrder = (f: PoForm) => postJson<{ no: string }>('/api/admin/purchase-orders', f)
export const updatePurchaseOrder = (no: string, f: PoForm) => postJson<void>(`/api/admin/purchase-orders/${enc(no)}`, f)
export const confirmPurchaseOrder = (no: string) => postJson<void>(`/api/admin/purchase-orders/${enc(no)}/confirm`, {})
export const cancelPurchaseOrder = (no: string) => postJson<void>(`/api/admin/purchase-orders/${enc(no)}/cancel`, {})
export const closePurchaseOrder = (no: string, reason: string) => postJson<void>(`/api/admin/purchase-orders/${enc(no)}/close`, { reason })
export const changeExpectedDate = (no: string, seq: number, date: string, reason: string) =>
  postJson<void>(`/api/admin/purchase-orders/${enc(no)}/expected-date`, { seq, date, reason })
export const receivePurchaseOrder = (no: string, invoiceNo: string, memo: string, lines: { seq: number; normal: number; defect: number }[]) =>
  postJson<{ no: string }>(`/api/admin/purchase-orders/${enc(no)}/receipts`, { invoiceNo, memo, lines })
