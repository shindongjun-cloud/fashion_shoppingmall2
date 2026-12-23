// 데이터 점검 (backend/.../check/). 최고 관리자만, 관리자 대시보드 카드에서 써요
import { postJson } from './auth'
import { getJson } from './admin'

export type IntegrityItem = { id: string; area: string; title: string; count: number; samples: string[]; error: string | null }
export type IntegrityReport = { checkedAt: string; total: number; problems: number; errors: number; items: IntegrityItem[] }

export const fetchIntegrity = () => getJson<IntegrityReport>('/api/admin/integrity')
export const runIntegrity = () => postJson<IntegrityReport>('/api/admin/integrity/run', {})
