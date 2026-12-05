// 관리자 주문 화면 도우미 (컴포넌트가 아닌 것들): 금액·날짜 표시, 주소 검색 조건, 검색어 종류
import { useSearchParams } from 'react-router'
import type { OrderQuery } from '../api/adminOrder'

export const won = (n: number) => `${n.toLocaleString('ko-KR')}원`
/** '2026-12-04T14:02:11.123' → '12-04 14:02' */
export const shortDt = (s: string) => `${s.slice(5, 10)} ${s.slice(11, 16)}`

const pad = (n: number) => String(n).padStart(2, '0')
export const ymd = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
export const daysAgo = (n: number) => { const d = new Date(); d.setDate(d.getDate() - n); return ymd(d) }
export const monthsAgo = (n: number) => { const d = new Date(); d.setMonth(d.getMonth() - n); return ymd(d) }

/** 출고 기한까지 남은 날 → 글자·색 (지남·오늘은 빨강, 내일은 주황) */
export function dueInfo(due: string) {
  const days = Math.round((new Date(due).getTime() - new Date(daysAgo(0)).getTime()) / 86400000)
  const label = days < 0 ? `${-days}일 지남` : days === 0 ? '오늘' : `D-${days}`
  const cls = days <= 0 ? 'due due-late' : days === 1 ? 'due due-soon' : 'due'
  return { label, cls }
}

/** 주소 검색 조건 ↔ 화면. 기간을 비우면 전체 (처리할 주문이 기간 밖에 숨지 않게) */
export function useOrderQuery(): [OrderQuery, (q: OrderQuery) => void] {
  const [params, setParams] = useSearchParams()
  const q: OrderQuery = {
    from: params.get('from') ?? undefined,
    to: params.get('to') ?? undefined,
    keywordType: params.get('keywordType') ?? undefined,
    keyword: params.get('keyword') ?? undefined,
    sort: params.get('sort') ?? undefined,
    page: Number(params.get('page') ?? '1') || 1,
    size: Number(params.get('size') ?? '20') || 20,
  }
  const set = (next: OrderQuery) => {
    const p = new URLSearchParams(params)
    for (const [k, v] of Object.entries(next)) {
      if (v === undefined || v === '' || (k === 'page' && v === 1) || (k === 'size' && v === 20)) p.delete(k)
      else p.set(k, String(v))
    }
    setParams(p)
  }
  return [q, set]
}

export type KeywordOption = { value: string; label: string; placeholder: string }

export const ORDER_KEYWORDS: KeywordOption[] = [
  { value: 'ORDER_NO', label: '주문번호', placeholder: '20261204-12345678 (앞부분만 넣어도 돼요)' },
  { value: 'ORDERER_PHONE', label: '주문자 휴대폰', placeholder: '010-1234-5678 (번호 전체)' },
  { value: 'RECIPIENT_PHONE', label: '수령자 휴대폰', placeholder: '010-1234-5678 (번호 전체)' },
]
