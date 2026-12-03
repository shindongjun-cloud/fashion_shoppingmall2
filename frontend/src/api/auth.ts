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

export async function postJson<T>(url: string, body: unknown): Promise<T> {
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...(await csrfHeader()) },
    body: JSON.stringify(body),
  })
  if (res.status === 204) return undefined as T
  const data = await res.json().catch(() => null)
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
}

export const signup = (input: SignupInput) => postJson<Me>('/api/auth/signup', input)
export const login = (loginId: string, password: string, remember: boolean) =>
  postJson<Me>('/api/auth/login', { loginId, password, remember })
export const logout = () => postJson<void>('/api/auth/logout', {})
