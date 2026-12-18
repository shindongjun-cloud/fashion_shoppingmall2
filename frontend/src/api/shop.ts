// 사이트 하단·약관·이용안내용 공개 정보 (backend/.../shop/ShopInfoController.java)
import { getJson } from './admin'

export type ShopInfo = {
  companyName: string; representativeName: string; businessAddress: string; complaintAddress: string | null; mainPhone: string
  mainEmail: string; businessNo: string; mailOrderReportNo: string; hostingProviderName: string; privacyOfficerName: string
  privacyOfficerContact: string; baseShippingFee: number; freeShippingThreshold: number; jejuSurcharge: number; remoteSurcharge: number
  returnOneWayFee: number; exchangeRoundTripFee: number
}
export type TermsDoc = { type: string; version: string; title: string; content: string; startAt: string }

let cached: Promise<ShopInfo> | null = null
/** 사업자 정보는 자주 안 바뀌어서 한 번만 불러요 (실패하면 다음에 다시) */
export const fetchShopInfo = () => {
  cached ??= getJson<ShopInfo>('/api/shop-info').catch((e) => { cached = null; throw e })
  return cached
}
export const fetchTerms = (type: string) => getJson<TermsDoc>(`/api/terms/view/${type}`)

/** 고객센터 운영 시간 (데모 값) */
export const CS_HOURS = { weekday: '평일 10:00 - 17:00', lunch: '점심 12:00 - 13:00', off: '토·일·공휴일 휴무' }
