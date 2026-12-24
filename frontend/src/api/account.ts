import { postJson, type Me } from './auth'
import { getJson } from './admin'
import type { NewAddress } from './order'

// 내 계정 관리 + 아이디 찾기·비밀번호 재설정 + AI 에이전트 연결

// 인증 코드는 응답에 없어요: 메일(데모: Mailpit 메일함)로만 가요 (2026-12-24 보안 점검)
export type CodeSent = { verificationId: number; expiresInSeconds: number }

export const changePassword = (current: string, next: string) => postJson<void>('/api/me/password', { current, next })
export const changePhone = (phone: string, verificationId: number) => postJson<Me>('/api/me/phone', { phone, verificationId })
export const sendEmailChangeCode = (email: string) => postJson<CodeSent>('/api/me/email/code', { email })
export const changeEmail = (email: string, verificationId: number, code: string) => postJson<Me>('/api/me/email', { email, verificationId, code })
export const setMarketing = (agree: boolean) => postJson<Me>('/api/me/marketing', { agree })

export type Address = NewAddress & { addressSeq: number }
export const fetchAddresses = () => getJson<Address[]>('/api/me/addresses')
export const updateAddress = (seq: number, a: NewAddress) => postJson<Address[]>(`/api/me/addresses/${seq}`, a)
export const deleteAddress = (seq: number) => postJson<Address[]>(`/api/me/addresses/${seq}/delete`, {})
export const setDefaultAddress = (seq: number) => postJson<Address[]>(`/api/me/addresses/${seq}/default`, {})

// 아이디 찾기·재설정 코드 요청은 맞든 틀리든 같은 응답이에요(회원인지 알려 주지 않아요). 결과는 가입 이메일로만 가요
export const findLoginId = (name: string, email: string) => postJson<{ sent: boolean }>('/api/auth/find-id', { name, email })
export const sendResetCode = (loginId: string, email: string) => postJson<{ expiresInSeconds: number }>('/api/auth/password-reset/code', { loginId, email })
export const resetPassword = (loginId: string, email: string, code: string, password: string) =>
  postJson<void>('/api/auth/password-reset', { loginId, email, code, password })

// ---- AI 에이전트 (회원)
export type ConnectInfo = { clientCode: string; serviceName: string; operatorName: string; level: string; levelName: string; consentText: string; days: number; redirectUri: string
  /** 동의 표: 이 화면에서 본 단계만 발급돼요(10분, 한 번). 로그인한 회원만 받아요 */
  consentTicket: string }
export type MyGrant = { grantId: number; serviceName: string; level: string; status: string; createdAt: string; expiresAt: string; dailyLimit: number; consentText: string; lastUsedAt: string | null }

export function fetchConnectInfo(client: string, level: string | null, redirectUri: string | null) {
  const q = new URLSearchParams()
  if (level) q.set('level', level)
  if (redirectUri) q.set('redirect_uri', redirectUri)
  return getJson<ConnectInfo>(`/api/agent-connect/${encodeURIComponent(client)}?${q}`)
}
export const connectAgent = (client: string, body: { consentTicket: string; level: string; days: number; dailyLimit: number; state: string | null }) =>
  postJson<{ redirectTo: string }>(`/api/agent-connect/${encodeURIComponent(client)}`, body)
export const fetchMyAgents = () => getJson<MyGrant[]>('/api/me/agents')
export const revokeAgent = (grantId: number) => postJson<MyGrant[]>(`/api/me/agents/${grantId}/revoke`, {})

export const AGENT_LEVEL_LABEL: Record<string, string> = { VIEW_PRODUCT: '상품 조회', VIEW_CART: '장바구니 보기', EDIT_CART: '장바구니 담기·빼기' }
export const GRANT_STATUS_LABEL: Record<string, string> = { ACTIVE: '사용 중', PAUSED: '일시 정지', EXPIRED: '만료', REVOKED: '철회' }
