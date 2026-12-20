import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError } from '../api/auth'
import type { CartLine } from '../api/cart'
import { formatPrice } from '../api/product'
import { useAuth } from '../auth/AuthContext'
import { useCart } from '../cart/CartContext'

// 장바구니: 줄마다 선택·수량·빼기. 합계는 "선택했고 지금 살 수 있는 줄"만.
// 품절·판매 종료·재고 부족·1회 최대 수량 초과 줄은 남겨 두고 이유를 보여 줘요(주문에서는 빠져요).
export default function CartPage() {
  const { me } = useAuth()
  const navigate = useNavigate()
  const { cart, loading, mergeNotice, clearMergeNotice, update, selectAll, remove, refresh } = useCart()
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  // 들어올 때마다 서버 장바구니를 다시 읽어요. 화면을 연 뒤 AI 에이전트가 담거나 뺀 상품도 보이게
  // (장바구니는 사이트를 열 때 한 번 읽어 두고 함께 쓰는 값이라, 다시 읽지 않으면 바깥에서 바뀐 걸 몰라요)
  useEffect(() => {
    if (me) refresh().catch(() => { /* 실패하면 갖고 있던 값을 그대로 보여 줘요 */ })
  }, [me, refresh])

  const run = async (job: () => Promise<void>) => {
    setBusy(true)
    setError(null)
    try {
      await job()
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '처리하지 못했어요. 잠시 뒤에 다시 해 주세요')
    } finally {
      setBusy(false)
    }
  }

  if (loading) return <p className="hint">불러오는 중…</p>

  const lines = cart.lines
  const allSelected = lines.length > 0 && lines.every((l) => l.selected)
  const unbuyable = lines.filter((l) => l.state === 'SOLD_OUT' || l.state === 'UNAVAILABLE')
  const selectedCodes = lines.filter((l) => l.selected).map((l) => l.skuCode)

  return (
    <section className="cart">
      <h1>장바구니</h1>
      {mergeNotice && (
        <p className="welcome cart-notice">
          {mergeNotice} <button type="button" className="link small" onClick={clearMergeNotice}>닫기</button>
        </p>
      )}
      {!me && lines.length > 0 && (
        <p className="hint">로그인하지 않아서 이 브라우저에만 저장돼 있어요. 로그인하면 회원 장바구니로 옮겨져요.</p>
      )}
      {error && <div className="form-error"><p>{error}</p></div>}

      {lines.length === 0 ? (
        <div className="cart-empty">
          <p>장바구니가 비어 있어요.</p>
          <Link to="/" className="btn-sub">상품 보러 가기</Link>
        </div>
      ) : (
        <div className="cart-body">
          <div className="cart-lines">
            <div className="cart-toolbar">
              <label className="check">
                <input type="checkbox" checked={allSelected} disabled={busy}
                       onChange={(e) => run(() => selectAll(e.target.checked))} />
                전체 선택 ({lines.filter((l) => l.selected).length}/{lines.length})
              </label>
              <span className="cart-tools">
                <button type="button" disabled={busy || selectedCodes.length === 0}
                        onClick={() => run(() => remove(selectedCodes))}>선택 삭제</button>
                {unbuyable.length > 0 && (
                  <button type="button" disabled={busy} onClick={() => run(() => remove(unbuyable.map((l) => l.skuCode)))}>
                    품절·판매 종료 삭제
                  </button>
                )}
              </span>
            </div>
            <ul>
              {lines.map((l) => <Line key={l.skuCode} line={l} busy={busy} run={run} update={update} remove={remove} />)}
            </ul>
          </div>

          <aside className="cart-summary">
            <h2>결제 예정 금액</h2>
            <dl>
              <dt>상품 금액 ({cart.selectedCount}개 상품)</dt><dd>{formatPrice(cart.selectedTotal)}</dd>
              <dt>배송비</dt><dd className="muted">주문할 때 계산</dd>
            </dl>
            <p className="cart-total"><span>합계</span><strong>{formatPrice(cart.selectedTotal)}</strong></p>
            <button type="button" className="btn-main" disabled={busy || cart.selectedCount === 0}
                    onClick={() => navigate(me ? '/checkout' : '/login?next=/checkout')}>
              {cart.selectedCount === 0 ? '주문할 상품을 골라 주세요' : me ? '주문하기' : '로그인하고 주문하기'}
            </button>
            {!me && (
              <>
                <button type="button" className="btn-sub" disabled={busy || cart.selectedCount === 0}
                        onClick={() => navigate('/guest/checkout')}>비회원으로 주문하기</button>
                <p className="hint small">비회원 주문은 쿠폰·적립금을 쓸 수 없어요. 주문번호와 조회 비밀번호로 주문을 확인해요.</p>
              </>
            )}
            {lines.some((l) => l.selected && l.state !== 'OK') && (
              <p className="hint small">품절·재고 부족·수량 초과 줄은 고친 뒤에 주문할 수 있어요.</p>
            )}
            <p className="hint small">장바구니는 재고를 잡아 두지 않아요. 주문할 때 다시 확인해요.</p>
          </aside>
        </div>
      )}
    </section>
  )
}

type LineProps = {
  line: CartLine
  busy: boolean
  run: (job: () => Promise<void>) => Promise<void>
  update: (skuCode: string, change: { quantity?: number; selected?: boolean }) => Promise<void>
  remove: (skuCodes: string[]) => Promise<void>
}

function Line({ line: l, busy, run, update, remove }: LineProps) {
  const dead = l.state === 'SOLD_OUT' || l.state === 'UNAVAILABLE'
  const setQty = (q: number) => run(() => update(l.skuCode, { quantity: q }))
  return (
    <li className={`cart-line${dead ? ' dead' : ''}`}>
      <input type="checkbox" aria-label={`${l.productName} 선택`} checked={l.selected} disabled={busy}
             onChange={(e) => run(() => update(l.skuCode, { selected: e.target.checked }))} />
      <Link to={`/products/${l.productCode}?color=${l.colorCode}`} className="cart-thumb">
        {l.imageUrl ? <img src={l.imageUrl} alt="" /> : <span />}
      </Link>
      <div className="cart-info">
        <Link to={`/products/${l.productCode}?color=${l.colorCode}`} className="cart-name">{l.productName}</Link>
        <p className="cart-option">{l.colorName} / {l.sizeName}</p>
        {l.price !== null && <p className="cart-unit">
          {l.listPrice != null && l.listPrice > l.price && <><s className="list-price">{formatPrice(l.listPrice)}</s> </>}{formatPrice(l.price)}
          {l.promotionName && <span className="cart-promo"> · {l.promotionName}</span>}
        </p>}
        {l.agentName && <p className="cart-agent">{l.agentName} 에이전트가 담음 · 수량을 고치면 내가 관리하는 상품이 돼요</p>}
        {l.message && <p className={`cart-msg ${l.state === 'OVER_LIMIT' || l.state === 'LOW_STOCK' ? 'warn' : 'bad'}`}>{l.message}</p>}
      </div>
      <div className="cart-qty">
        <div className="stepper">
          <button type="button" aria-label="하나 빼기" disabled={busy || dead || l.quantity <= 1} onClick={() => setQty(l.quantity - 1)}>−</button>
          <span aria-live="polite">{l.quantity}</span>
          <button type="button" aria-label="하나 더하기"
                  disabled={busy || dead || l.quantity >= 99 || (l.available !== null && l.quantity >= l.available)}
                  onClick={() => setQty(l.quantity + 1)}>+</button>
        </div>
        {l.state === 'LOW_STOCK' && l.available !== null && l.available > 0 && (
          <button type="button" className="link small" disabled={busy} onClick={() => setQty(l.available!)}>{l.available}개로 줄이기</button>
        )}
      </div>
      <div className="cart-line-total">{l.price !== null && !dead ? formatPrice(l.lineTotal) : '-'}</div>
      <button type="button" className="cart-remove" aria-label={`${l.productName} 빼기`} disabled={busy}
              onClick={() => run(() => remove([l.skuCode]))}>×</button>
    </li>
  )
}
