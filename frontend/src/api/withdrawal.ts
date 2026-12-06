import { postJson } from './auth'

export type MyWithdrawal = { status: 'HOLD' | 'GRACE'; holdReason: string | null; graceEndAt: string | null; requestedAt: string }

export const WITHDRAW_REASONS: { code: string; label: string }[] = [
  { code: 'PRODUCT', label: '상품 불만' }, { code: 'DELIVERY', label: '배송 불만' }, { code: 'LOW_USE', label: '이용 빈도 낮음' },
  { code: 'PRIVACY', label: '개인정보 우려' }, { code: 'ETC', label: '기타' },
]

/** 진행 중인 내 탈퇴 (없으면 null) */
export async function fetchMyWithdrawal(): Promise<MyWithdrawal | null> {
  const res = await fetch('/api/me/withdrawal')
  if (res.status === 204) return null
  if (!res.ok) throw new Error(`서버 응답 ${res.status}`)
  return res.json()
}

export const requestWithdrawal = (reasonType: string, reason: string) => postJson<MyWithdrawal>('/api/me/withdrawal', { reasonType, reason })
export const cancelWithdrawal = () => postJson<void>('/api/me/withdrawal/cancel', {})
