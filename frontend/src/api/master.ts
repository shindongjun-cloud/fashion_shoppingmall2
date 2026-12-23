// 기준 정보 관리 API (backend/.../master/MasterDataController.java). 최고 관리자만
import { postJson } from './auth'
import { getJson } from './admin'

export type CalendarDay = {
  date: string; legalBusinessDay: boolean; seq: number; shippingDay: boolean; courierPickupDay: boolean
  holidayType: string; holidayName: string | null; changeReason: string | null; status: string
}
export type CalendarMonth = { year: number; month: number; yearReady: boolean; plannedInYear: number; days: CalendarDay[] }
export type CodeGroup = { id: string; name: string; domain: string; manage: string; settingType: string; description: string | null; codes: number }
export type Code = {
  codeId: string; value: string; adminName: string; customerName: string | null; description: string | null
  order: number; settingValue: string | null; status: string
}
export type TermsRow = {
  id: number; type: string; typeName: string; version: string; title: string; required: boolean; startAt: string; status: string; current: boolean; length: number
}
export type TermsDoc = { id: number; type: string; version: string; title: string; content: string; required: boolean; startAt: string; status: string }
export type BusinessInfo = {
  id: number | null; companyName: string; representativeName: string; businessAddress: string; complaintAddress: string | null
  mainPhone: string; mainEmail: string; businessNo: string; mailOrderReportNo: string; reportAgencyName: string | null
  hostingProviderName: string | null; privacyOfficerName: string | null; privacyOfficerContact: string | null
  escrowProviderName: string | null; escrowConfirmNo: string | null; startAt: string; status: string; current: boolean; reason?: string
}
export type Zone = { seq: number; type: string; typeName: string; zipFrom: string; zipTo: string; name: string }
export type FeePolicy = {
  startAt: string; baseFee: number; freeThreshold: number; jejuFee: number; remoteFee: number; returnOneWayFee: number
  exchangeRoundTripFee: number; bounceBackFee: number; sizeExchangeFreeCount: number; changeReason: string | null
  status: string; current: boolean; zones: Zone[]
}
type Msg = { message: string }
const M = '/api/admin/master'
const at = (startAt: string) => `at=${encodeURIComponent(startAt)}`

// 서버는 "HOLIDAY_TYPE.NONE"처럼 그룹이 붙은 코드를 줘요 → 화면은 뒷부분만 써요
const tail = (s: string) => s.slice(s.indexOf('.') + 1)
export const fetchCalendar = (y: number, m: number) => getJson<CalendarMonth>(`${M}/calendar?year=${y}&month=${m}`)
  .then((c) => ({ ...c, days: c.days.map((d) => ({ ...d, holidayType: tail(d.holidayType), status: tail(d.status) })) }))
export const setCalendarDay = (date: string, body: { type: string; name: string; reason: string; confirmed: boolean }) =>
  postJson<Msg>(`${M}/calendar/${date}`, body)
export const confirmCalendarYear = (year: number, reason: string) => postJson<Msg>(`${M}/calendar/years/${year}/confirm`, { reason })
export const prepareCalendarYear = (year: number) => postJson<Msg>(`${M}/calendar/years/${year}/prepare`, {})

export const fetchCodeGroups = () => getJson<CodeGroup[]>(`${M}/code-groups`)
export const fetchCodes = (g: string) => getJson<Code[]>(`${M}/code-groups/${g}/codes`)
export const saveCode = (g: string, body: { value: string; adminName: string; customerName: string; description: string; order: number; settingValue: string; reason: string }) =>
  postJson<Msg>(`${M}/code-groups/${g}/codes`, body)
export const setCodeStatus = (g: string, v: string, active: boolean, reason: string) =>
  postJson<Msg>(`${M}/code-groups/${g}/codes/${v}/status`, { active, reason })

export const fetchTerms = () => getJson<TermsRow[]>(`${M}/terms`)
export const fetchTermsDoc = (id: number) => getJson<TermsDoc>(`${M}/terms/${id}`)
export type TermsForm = { type?: string; version: string; title: string; content: string; required: boolean; startAt: string; reason: string }
export const saveTerms = (id: number | null, f: TermsForm) => postJson<Msg & { id: number }>(id == null ? `${M}/terms` : `${M}/terms/${id}`, f)
export const finalizeTerms = (id: number, reason: string) => postJson<Msg>(`${M}/terms/${id}/finalize`, { reason })
export const deleteTerms = (id: number, reason: string) => postJson<Msg>(`${M}/terms/${id}/delete`, { reason })

export const fetchBusinessInfos = () => getJson<BusinessInfo[]>(`${M}/business-info`)
export const saveBusinessInfo = (id: number | null, f: BusinessInfo) =>
  postJson<Msg & { id: number }>(id == null ? `${M}/business-info` : `${M}/business-info/${id}`, f)
export const activateBusinessInfo = (id: number, reason: string) => postJson<Msg>(`${M}/business-info/${id}/activate`, { reason })
export const deleteBusinessInfo = (id: number, reason: string) => postJson<Msg>(`${M}/business-info/${id}/delete`, { reason })

export const fetchFeePolicies = () => getJson<FeePolicy[]>(`${M}/shipping-fees`)
export type FeeForm = Omit<FeePolicy, 'status' | 'current' | 'zones' | 'changeReason' | 'startAt'> & { startAt: string | null; reason: string }
export const saveFeePolicy = (original: string | null, f: FeeForm) =>
  postJson<Msg>(original ? `${M}/shipping-fees?${at(original)}` : `${M}/shipping-fees`, f)
export const addZone = (startAt: string, f: { type: string; zipFrom: string; zipTo: string; name: string; reason: string }) =>
  postJson<Msg>(`${M}/shipping-fees/zones?${at(startAt)}`, f)
export const deleteZone = (startAt: string, seq: number, reason: string) => postJson<Msg>(`${M}/shipping-fees/zones/${seq}/delete?${at(startAt)}`, { reason })
export const activateFeePolicy = (startAt: string, reason: string) => postJson<Msg>(`${M}/shipping-fees/activate?${at(startAt)}`, { reason })
export const deleteFeePolicy = (startAt: string, reason: string) => postJson<Msg>(`${M}/shipping-fees/delete?${at(startAt)}`, { reason })
