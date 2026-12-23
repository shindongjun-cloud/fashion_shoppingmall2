// 관리자 재고 관리 API (backend/.../inventory/AdminInventoryController.java)
import { postJson } from './auth'
import { getJson } from './admin'

export type StockRow = {
  skuId: number; skuCode: string; productCode: string; productName: string; colorName: string; sizeName: string; skuStatus: string
  productStatus: string; onHand: number; reserved: number; available: number; inspection: number; defect: number; hold: number
  sold30d: number; imageUrl: string | null
  /** 확정·부분 입고 발주에서 아직 안 들어온 수량 */
  incoming: number
}
export type StockPage = {
  items: StockRow[]; page: number; pageSize: number; total: number; totalPages: number; safetyStock: number; soldOutCount: number; lowCount: number
}
export type Location = { id: number; code: string; name: string; type: string; sellable: boolean; shippable: boolean }
export type SkuDetail = {
  skuId: number; skuCode: string; productName: string; colorName: string; sizeName: string
  balances: { locationId: number; locationName: string; locationType: string; sellable: boolean; grade: string; onHand: number; reserved: number }[]
  ledger: { at: string; locationName: string; grade: string; movement: string; change: number; balanceAfter: number; voucher: string | null; by: string | null }[]
}
export type AdjustmentRow = {
  adjustmentNo: string; type: string; status: string; skuCode: string; productName: string; option: string; fromLocation: string
  toLocation: string | null; fromGrade: string; toGrade: string | null; quantity: number; reason: string; createdBy: string | null
  createdAt: string; approvedBy: string | null; approvedAt: string | null; mine: boolean
}

export const GRADE_LABEL: Record<string, string> = { NORMAL: '정상', INSPECTION: '검수 대기', DEFECT: '불량', HOLD: '보류' }
export const ADJUST_TYPES = [
  { value: 'STOCKTAKE_DIFF', label: '실사 차이 (±, 승인 필요)' },
  { value: 'MOVE', label: '위치 이동' },
  { value: 'GRADE_CHANGE', label: '등급 변경 (예: 불량 → 정상)' },
  { value: 'DAMAGED', label: '파손 (승인 필요)' },
  { value: 'LOST', label: '분실 (승인 필요)' },
  { value: 'DISPOSAL', label: '폐기 (승인 필요)' },
  { value: 'LIQUIDATION', label: '재고 처분 (승인 필요)' },
]
export const ADJUST_LABEL: Record<string, string> = Object.fromEntries(ADJUST_TYPES.map((t) => [t.value, t.label.split(' (')[0]]))
export const ADJUST_STATUS: Record<string, string> = { DRAFT: '작성', PENDING_APPROVAL: '승인 대기', DONE: '반영', CANCELED: '취소' }
export const INVENTORY_EDIT_ROLES = 'inventory.edit'   // 권한 코드 (DB 역할 권한)

function qs(q: Record<string, string | number | undefined>) {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) if (v !== undefined && v !== '') p.set(k, String(v))
  return p.toString()
}

export const fetchStock = (q: { view?: string; keyword?: string; sort?: string; page?: number; size?: number }) =>
  getJson<StockPage>(`/api/admin/inventory?${qs(q)}`)
export const fetchSku = (skuId: number) => getJson<SkuDetail>(`/api/admin/inventory/skus/${skuId}`)
export const fetchLocations = () => getJson<Location[]>('/api/admin/inventory/locations')
export const setSafetyStock = (value: number) => postJson<void>('/api/admin/inventory/safety-stock', { value })
export const receiveStock = (locationId: number, lines: { skuId: number; normal: number; defect: number }[], memo: string) =>
  postJson<{ no: string }>('/api/admin/inventory/receipts', { locationId, lines, memo })
export const adjustStock = (r: { type: string; skuId: number; fromLocationId: number; toLocationId?: number | null; fromGrade: string; toGrade?: string | null; quantity: number; reason: string }) =>
  postJson<{ no: string }>('/api/admin/inventory/adjustments', r)
export const fetchAdjustments = (status: 'ALL' | 'PENDING') => getJson<AdjustmentRow[]>(`/api/admin/inventory/adjustments?status=${status}`)
export const approveAdjustment = (no: string) => postJson<void>(`/api/admin/inventory/adjustments/${encodeURIComponent(no)}/approve`, {})
export const cancelAdjustment = (no: string) => postJson<void>(`/api/admin/inventory/adjustments/${encodeURIComponent(no)}/cancel`, {})
