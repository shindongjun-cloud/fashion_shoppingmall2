// 장바구니 API (backend/.../cart/CartController.java)
// 회원: 서버(DB)에 저장. 비회원: 이 브라우저(localStorage)에 저장하고, 보여 줄 때만 서버에 지금 가격·재고를 물어봐요.
import { ApiError, customerSessionExpired, postJson } from './auth'

export type LineState = 'OK' | 'SOLD_OUT' | 'LOW_STOCK' | 'OVER_LIMIT' | 'UNAVAILABLE'

export type CartLine = {
  skuCode: string
  productCode: string
  productName: string
  colorCode: string
  colorName: string
  sizeName: string
  imageUrl: string | null
  price: number | null
  quantity: number
  selected: boolean
  available: number | null
  maxOrderQuantity: number
  state: LineState
  message: string | null
  lineTotal: number
  agentName?: string | null   // AI 에이전트가 담았고 아직 그 에이전트가 관리하는 줄
  listPrice?: number | null   // 정가 (price는 할인 행사를 뺀 판매가)
  promotionName?: string | null
}

export type CartView = { lines: CartLine[]; selectedCount: number; selectedTotal: number; totalQuantity: number }
export type CartItem = { skuCode: string; quantity: number; selected: boolean }
export type MergeResult = { cart: CartView; merged: number; skipped: string[] }

export const EMPTY_CART: CartView = { lines: [], selectedCount: 0, selectedTotal: 0, totalQuantity: 0 }

export async function fetchCart(): Promise<CartView> {
  const res = await fetch('/api/cart')
  if (res.status === 401) throw customerSessionExpired('/api/cart')
  if (!res.ok) throw new ApiError([`서버 응답 ${res.status}`])
  return res.json()
}

export const addToCart = (skuCode: string, quantity: number) => postJson<CartView>('/api/cart/items', { skuCode, quantity })
export const updateCartItem = (skuCode: string, change: { quantity?: number; selected?: boolean }) =>
  postJson<CartView>(`/api/cart/items/${encodeURIComponent(skuCode)}`, change)
export const selectAllCart = (selected: boolean) => postJson<CartView>('/api/cart/selection', { selected })
export const removeFromCart = (skuCodes: string[]) => postJson<CartView>('/api/cart/remove', { skuCodes })
export const mergeCart = (items: CartItem[]) => postJson<MergeResult>('/api/cart/merge', { items })
export const previewCart = (items: CartItem[]) => postJson<CartView>('/api/cart/preview', { items })

// ---------------------------------------------------------------- 비회원 장바구니 (이 브라우저에만)
const KEY = 'shop-cart-v1'

export function readGuestCart(): CartItem[] {
  try {
    const v = JSON.parse(localStorage.getItem(KEY) ?? '[]')
    return Array.isArray(v) ? v.filter((x) => typeof x?.skuCode === 'string' && Number.isInteger(x?.quantity)) : []
  } catch {
    return []
  }
}

export function writeGuestCart(items: CartItem[]) {
  if (items.length === 0) localStorage.removeItem(KEY)
  else localStorage.setItem(KEY, JSON.stringify(items))
}
