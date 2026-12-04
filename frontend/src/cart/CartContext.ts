import { createContext, useContext } from 'react'
import { EMPTY_CART, type CartView } from '../api/cart'

// 장바구니를 머리글(개수)·상품 상세(담기)·장바구니 화면이 같이 써요.
// 회원이면 서버, 비회원이면 이 브라우저에 저장해요. 화면 코드는 그 차이를 몰라도 돼요.
export type CartState = {
  cart: CartView
  loading: boolean
  /** 로그인하면서 비회원 장바구니를 합친 결과 안내 (한 번 보여 주고 지워요) */
  mergeNotice: string | null
  clearMergeNotice: () => void
  add: (skuCode: string, quantity: number) => Promise<void>
  update: (skuCode: string, change: { quantity?: number; selected?: boolean }) => Promise<void>
  selectAll: (selected: boolean) => Promise<void>
  remove: (skuCodes: string[]) => Promise<void>
  refresh: () => Promise<void>
}

export const CartContext = createContext<CartState>({
  cart: EMPTY_CART,
  loading: true,
  mergeNotice: null,
  clearMergeNotice: () => {},
  add: async () => {},
  update: async () => {},
  selectAll: async () => {},
  remove: async () => {},
  refresh: async () => {},
})

export const useCart = () => useContext(CartContext)
