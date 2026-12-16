import { postJson } from './auth'
import { getJson } from './admin'

// AI 에이전트 체험 (데모 전용). 서버 안의 가짜 에이전트가 공개 에이전트 API(/api/agent/**)를 진짜로 불러요

export type DemoStatus = { clientCode: string; serviceName: string; redirectUri: string; keyPrefix: string; connected: boolean; hasAccessToken: boolean }
export type Exchange = { method: string; path: string; requestHeaders: Record<string, string>; requestBody: string | null; status: number; responseBody: string }

export const fetchDemoStatus = () => getJson<DemoStatus>('/api/demo/agent/status')
export const demoReceive = (redirectTo: string) => postJson<DemoStatus>('/api/demo/agent/receive', { redirectTo })
export const demoToken = () => postJson<Exchange>('/api/demo/agent/token', {})
export const demoSearch = (q: string) => getJson<Exchange>(`/api/demo/agent/products?q=${encodeURIComponent(q)}`)
export const demoProduct = (code: string) => getJson<Exchange>(`/api/demo/agent/products/${encodeURIComponent(code)}`)
export const demoCart = () => getJson<Exchange>('/api/demo/agent/cart')
export const demoAdd = (skuCode: string, quantity: number) => postJson<Exchange>('/api/demo/agent/cart/add', { skuCode, quantity })
export const demoRemove = (skuCode: string) => postJson<Exchange>('/api/demo/agent/cart/remove', { skuCode })
export const demoReset = () => postJson<void>('/api/demo/agent/reset', {})

/** 응답 본문(JSON 문자열)을 객체로. JSON이 아니면 null */
export function parseBody<T>(ex: Exchange | null | undefined): T | null {
  if (!ex?.responseBody) return null
  try { return JSON.parse(ex.responseBody) as T } catch { return null }
}
