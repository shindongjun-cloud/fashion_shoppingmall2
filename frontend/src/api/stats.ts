// 통계·탈퇴 회원 API (backend/.../stats/AdminStatsController.java) — 읽기 전용
import { getJson } from './admin'

export const STATS_ROLES = 'stats.view'   // 권한 코드 (DB 역할 권한)
export const WITHDRAWAL_ROLES = 'withdrawal.view'   // 권한 코드 (DB 역할 권한)

export type Daily = { date: string; paid: number; refunded: number; net: number; orders: number }
export type RankRow = { rank: number; productCode: string; productName: string; option: string; quantity: number; amount: number }
export type Today = {
  date: string; paid: number; paidCount: number; refunded: number; net: number; claims: number; shipped: number; delivered: number
  last7: Daily[]; avg7: number; topToday: RankRow[]; topCart: RankRow[]
}
export type SalesRow = {
  period: string; orders: number; items: number; itemsTotal: number; coupon: number; point: number; shipping: number; paid: number; refunded: number; net: number
}
export type BuyerRow = { rank: number; memberId: number; name: string | null; status: string; orders: number; paid: number; refunded: number; net: number; lastPaidAt: string | null }
export type WithdrawalRow = {
  withdrawalId: number; memberId: number; name: string | null; reasonType: string; reason: string | null; status: string
  requestedAt: string; graceEndAt: string | null; rejoinCheckEndAt: string | null
}

const qs = (o: Record<string, string | number | undefined>) => {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(o)) if (v !== undefined && v !== '') p.set(k, String(v))
  return p.toString()
}
// 메인 대시보드 (period: DAY 오늘 / MONTH 이번 달 / YEAR 올해 누적)
export type Kpi = { paid: number; orders: number; refunded: number; net: number; avgOrder: number }
export type OverviewPoint = { label: number; cur: number | null; prev: number | null }
export type Share = { name: string; amount: number }
export type Overview = {
  period: 'DAY' | 'MONTH' | 'YEAR'; now: string; from: string; prevFrom: string; prevTo: string; cur: Kpi; prev: Kpi
  series: OverviewPoint[]; categories: Share[]; methods: Share[]; top: RankRow[]
}
export const fetchOverview = (period: string) => getJson<Overview>(`/api/admin/stats/overview?${qs({ period })}`)
export const fetchToday = () => getJson<Today>('/api/admin/stats/today')
export const fetchSales = (unit: string, from: string, to: string) => getJson<SalesRow[]>(`/api/admin/stats/sales?${qs({ unit, from, to })}`)
export const fetchProductRank = (from: string, to: string, keyword: string) => getJson<RankRow[]>(`/api/admin/stats/products?${qs({ from, to, keyword })}`)
export const fetchCartRank = () => getJson<RankRow[]>('/api/admin/stats/carts')
export type CategoryRankRow = { rank: number; categoryId: number; categoryName: string; quantity: number; amount: number }
export type ClaimRankRow = { rank: number; productCode: string; productName: string; sold: number; canceled: number; returned: number; rate: number }
export const fetchCategoryRank = (from: string, to: string) => getJson<CategoryRankRow[]>(`/api/admin/stats/categories?${qs({ from, to })}`)
export const fetchClaimRank = (from: string, to: string, by: string) => getJson<ClaimRankRow[]>(`/api/admin/stats/claims?${qs({ from, to, by })}`)
export const fetchBuyers = (from: string, to: string) => getJson<BuyerRow[]>(`/api/admin/stats/buyers?${qs({ from, to })}`)
export const fetchWithdrawals = (q: { status: string; reasonType: string; from: string; to: string }) =>
  getJson<WithdrawalRow[]>(`/api/admin/withdrawals?${qs(q)}`)

export const WITHDRAWAL_STATUS: Record<string, string> = { HOLD: '보류', GRACE: '유예 중(철회 가능)', DONE: '탈퇴 완료', CANCELED: '철회' }
export const WITHDRAW_REASON: Record<string, string> = { LOW_USE: '이용 빈도 낮음', PRODUCT: '상품 불만', DELIVERY: '배송 불만', PRIVACY: '개인정보 우려', ETC: '기타' }
