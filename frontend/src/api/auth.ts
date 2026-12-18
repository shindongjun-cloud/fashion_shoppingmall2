// 회원가입·로그인 API (backend/.../customer/AuthController.java)
// 로그인 쿠키(shop_session)는 브라우저가 알아서 보내요. 화면 코드는 그 값을 볼 수 없어요(HttpOnly).
// 쓰기 요청(POST)에는 CSRF 토큰을 헤더로 붙여야 해요: XSRF-TOKEN 쿠키 값 → X-XSRF-TOKEN 헤더

export type Me = {
  memberId: number
  nameMasked: string
  emailMasked: string
  phoneMasked: string
  loginId: string | null
  joinedAt: string
  marketingAgreed: boolean
  status: string
}

export type Terms = { termsId: number; type: string; version: string; title: string; content: string; required: boolean }

/** 서버가 알려 준 문제들 (예: ["이미 쓰는 아이디예요"]) */
export class ApiError extends Error {
  problems: string[]
  constructor(problems: string[]) {
    super(problems[0] ?? '요청을 처리할 수 없어요')
    this.problems = problems
  }
}

function readCookie(name: string): string | null {
  const hit = document.cookie.split('; ').find((c) => c.startsWith(name + '='))
  return hit ? decodeURIComponent(hit.slice(name.length + 1)) : null
}

export async function csrfHeader(): Promise<Record<string, string>> {
  let token = readCookie('XSRF-TOKEN')
  if (!token) {
    await fetch('/api/csrf')   // 이 요청의 응답이 XSRF-TOKEN 쿠키를 심어 줘요
    token = readCookie('XSRF-TOKEN')
  }
  return token ? { 'X-XSRF-TOKEN': token } : {}
}

/** 고객 로그인이 서버에서 사라졌을 때(만료·로그아웃·DB 초기화) 화면 전체에 알리는 이벤트 이름 */
export const SESSION_EXPIRED_EVENT = 'shop:session-expired'
export const SESSION_EXPIRED_TEXT = '로그인 시간이 끝났어요. 다시 로그인해 주세요'

/** 고객 요청이 401(로그인 없음)로 돌아오면: 로그인 상태를 비우라고 알리고, 쉬운 말 오류를 돌려줘요. 관리자 요청은 따로 처리해요 */
export function customerSessionExpired(url: string): ApiError {
  if (!url.startsWith('/api/admin')) window.dispatchEvent(new Event(SESSION_EXPIRED_EVENT))
  return new ApiError([SESSION_EXPIRED_TEXT])
}

export async function postJson<T>(url: string, body: unknown): Promise<T> {
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...(await csrfHeader()) },
    body: JSON.stringify(body),
  })
  if (res.status === 204) return undefined as T
  const data = await res.json().catch(() => null)
  // 로그인 실패처럼 서버가 이유를 적어 보낸 401은 그대로, 이유 없는 401(로그인이 사라짐)만 만료로 봐요
  if (res.status === 401 && !data?.problems && !url.startsWith('/api/admin')) throw customerSessionExpired(url)
  if (!res.ok) {
    throw new ApiError(data?.problems ?? [res.status === 403 ? '요청이 막혔어요. 새로고침한 뒤 다시 해 주세요' : `서버 응답 ${res.status}`])
  }
  return data as T
}

/** 로그인했으면 내 정보, 아니면 null */
export async function fetchMe(signal?: AbortSignal): Promise<Me | null> {
  const res = await fetch('/api/me', { signal })
  if (res.status === 401) return null
  if (!res.ok) throw new Error(`서버 응답 ${res.status}`)
  return res.json()
}

export async function fetchSignupTerms(signal?: AbortSignal): Promise<Terms[]> {
  const res = await fetch('/api/terms/signup', { signal })
  if (!res.ok) throw new Error(`서버 응답 ${res.status}`)
  return res.json()
}

export const sendSignupCode = (email: string) =>
  postJson<{ verificationId: number; expiresInSeconds: number; demoCode?: string }>('/api/auth/signup/code', { email })

/** 휴대폰 인증번호 (데모: 가짜 문자 → Mailpit 메일함에서도 볼 수 있어요). change = 로그인한 회원의 휴대폰 변경 */
export type PhoneCodeSent = { verificationId: number; expiresInSeconds: number; demoCode?: string }
export const sendPhoneCode = (phone: string, change = false) =>
  postJson<PhoneCodeSent>(change ? '/api/me/phone/code' : '/api/auth/phone/code', { phone })
export const verifyPhone = (verificationId: number, phone: string, code: string) =>
  postJson<{ verified: boolean }>('/api/auth/phone/verify', { verificationId, phone, code })

export type SignupInput = {
  verificationId: number
  code: string
  email: string
  name: string
  birthDate: string
  phone: string
  loginId: string
  password: string
  agreeService: boolean
  agreePrivacy: boolean
  agreePurchase: boolean
  agreeMarketing: boolean
  phoneVerificationId: number | null
}

export const signup = (input: SignupInput) => postJson<Me>('/api/auth/signup', input)
export const login = (loginId: string, password: string, remember: boolean) =>
  postJson<Me>('/api/auth/login', { loginId, password, remember })
export const logout = () => postJson<void>('/api/auth/logout', {})
