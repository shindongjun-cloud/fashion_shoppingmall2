import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react'
import { ApiError } from '../api/auth'
import {
  addToCart, EMPTY_CART, fetchCart, mergeCart, previewCart, readGuestCart, removeFromCart, selectAllCart,
  updateCartItem, writeGuestCart, type CartItem, type CartView,
} from '../api/cart'
import { useAuth } from '../auth/AuthContext'
import { CartContext } from './CartContext'

const MAX_QUANTITY = 99

// 회원 → 서버 장바구니, 비회원 → 브라우저 장바구니.
// 로그인하는 순간 브라우저에 담아 둔 것을 회원 장바구니로 합치고 브라우저 쪽은 비워요.
export default function CartProvider({ children }: { children: ReactNode }) {
  const { me } = useAuth()
  const memberId = me === undefined ? undefined : me?.memberId ?? null   // undefined = 로그인 확인 중
  const [cart, setCart] = useState<CartView>(EMPTY_CART)
  const [loading, setLoading] = useState(true)
  const [mergeNotice, setMergeNotice] = useState<string | null>(null)

  const load = useCallback(async (): Promise<CartView> => {
    if (memberId) return fetchCart()
    const items = readGuestCart()
    return items.length ? previewCart(items) : EMPTY_CART
  }, [memberId])

  // 로그인 상태가 정해지거나 바뀔 때마다 (합치기 → 불러오기)
  useEffect(() => {
    if (memberId === undefined) return
    let alive = true
    const run = async () => {
      if (memberId) {
        const guest = readGuestCart()
        if (guest.length) {
          const r = await mergeCart(guest)
          writeGuestCart([])
          if (!alive) return
          setMergeNotice(r.skipped.length
            ? `로그인 전에 담은 상품을 장바구니에 합쳤어요. 일부는 못 담았어요: ${r.skipped.join(' / ')}`
            : r.merged ? '로그인 전에 담은 상품을 장바구니에 합쳤어요' : null)
          setCart(r.cart)
          return
        }
      }
      const v = await load()
      if (alive) setCart(v)
    }
    run().catch(() => { if (alive) setCart(EMPTY_CART) }).finally(() => { if (alive) setLoading(false) })
    return () => { alive = false }
  }, [memberId, load])

  const refresh = useCallback(async () => { setCart(await load()) }, [load])

  /** 비회원: 바꾼 목록을 서버에 미리 보여서, 그 상품 줄이 담을 수 없는 상태면 저장하지 않아요 */
  const saveGuest = useCallback(async (items: CartItem[], checkSku?: string) => {
    const view = items.length ? await previewCart(items) : EMPTY_CART
    if (checkSku) {
      const line = view.lines.find((l) => l.skuCode === checkSku)
      if (!line || line.state === 'UNAVAILABLE') throw new ApiError(['판매 중인 상품이 아니에요'])
      if (line.state === 'SOLD_OUT') throw new ApiError(['품절된 사이즈예요'])
      if (line.state === 'LOW_STOCK') throw new ApiError([`재고가 ${line.available}개 남았어요`])
    }
    writeGuestCart(items.filter((i) => view.lines.some((l) => l.skuCode === i.skuCode)))   // 없어진 상품은 정리
    setCart(view)
  }, [])

  const add = useCallback(async (skuCode: string, quantity: number) => {
    if (memberId) { setCart(await addToCart(skuCode, quantity)); return }
    const items = readGuestCart()
    const found = items.find((i) => i.skuCode === skuCode)
    const next = (found?.quantity ?? 0) + quantity
    if (next > MAX_QUANTITY) throw new ApiError([`한 상품은 장바구니에 ${MAX_QUANTITY}개까지 담을 수 있어요`])
    const changed = found
      ? items.map((i) => (i.skuCode === skuCode ? { ...i, quantity: next, selected: true } : i))
      : [{ skuCode, quantity, selected: true }, ...items]
    await saveGuest(changed, skuCode)
  }, [memberId, saveGuest])

  const update = useCallback(async (skuCode: string, change: { quantity?: number; selected?: boolean }) => {
    if (memberId) { setCart(await updateCartItem(skuCode, change)); return }
    const items = readGuestCart()
    const before = items.find((i) => i.skuCode === skuCode)
    if (!before) throw new ApiError(['장바구니에 없는 상품이에요. 새로고침해 주세요'])
    const changed = items.map((i) => (i.skuCode === skuCode ? { ...i, ...change } : i))
    const grew = change.quantity !== undefined && change.quantity > before.quantity
    await saveGuest(changed, grew ? skuCode : undefined)
  }, [memberId, saveGuest])

  const selectAll = useCallback(async (selected: boolean) => {
    if (memberId) { setCart(await selectAllCart(selected)); return }
    await saveGuest(readGuestCart().map((i) => ({ ...i, selected })))
  }, [memberId, saveGuest])

  const remove = useCallback(async (skuCodes: string[]) => {
    if (memberId) { setCart(await removeFromCart(skuCodes)); return }
    await saveGuest(readGuestCart().filter((i) => !skuCodes.includes(i.skuCode)))
  }, [memberId, saveGuest])

  const clearMergeNotice = useCallback(() => setMergeNotice(null), [])

  const value = useMemo(() => ({ cart, loading, mergeNotice, clearMergeNotice, add, update, selectAll, remove, refresh }),
    [cart, loading, mergeNotice, clearMergeNotice, add, update, selectAll, remove, refresh])
  return <CartContext value={value}>{children}</CartContext>
}
