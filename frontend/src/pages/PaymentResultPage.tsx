import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import { readGuestCart, writeGuestCart } from '../api/cart'
import { confirmPayment, failPayment, GUEST_PAID_KEY, paymentStatus, type PaymentOutcome } from '../api/order'
import { useAuth } from '../auth/AuthContext'
import { useCart } from '../cart/CartContext'

// 토스 결제창이 끝나면 이 화면으로 돌아와요.
// - 성공 주소: ?paymentKey=…&orderId=…&amount=… → 서버에 승인 요청 → 결제 완료면 주문 상세로
//   응답이 늦으면 "확인 중"으로 두고 3초마다 다시 물어봐요 (돈이 빠졌을 수 있어서 실패로 단정하지 않아요)
// - 실패 주소: ?code=…&message=…&orderId=… → 서버에 기록 → 안내 문구는 서버가 정한 것만 보여 줘요 (주소의 message는 안 씀)
export default function PaymentResultPage({ kind }: { kind: 'success' | 'fail' }) {
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const { refresh } = useCart()
  const { me } = useAuth()
  const [outcome, setOutcome] = useState<PaymentOutcome | null>(null)
  const [error, setError] = useState<string | null>(null)
  const sentRef = useRef(false)
  const pgOrderNo = params.get('orderId')

  useEffect(() => {
    if (sentRef.current) return   // 개발 모드에서 두 번 보내지 않게
    sentRef.current = true
    const job = kind === 'success'
      ? confirmPayment(params.get('paymentKey') ?? '', pgOrderNo ?? '', Number(params.get('amount')))
      : failPayment(pgOrderNo, params.get('code'), params.get('message'))
    job.then(setOutcome).catch((e) => {
      if (e instanceof ApiError && e.message === 'LOGIN') navigate(`/login?next=${encodeURIComponent(location.pathname + location.search)}`)
      else setError(e instanceof ApiError ? e.message : '결제 결과를 확인하지 못했어요. 주문 내역에서 확인해 주세요')
    })
  }, [kind, params, pgOrderNo, navigate])

  // 확인 중이면 3초마다 다시 물어봐요
  useEffect(() => {
    if (outcome?.result !== 'PROCESSING' || !pgOrderNo) return
    const t = setTimeout(() => { paymentStatus(pgOrderNo).then(setOutcome).catch(() => {}) }, 3000)
    return () => clearTimeout(t)
  }, [outcome, pgOrderNo])

  // 결제 완료 → 장바구니 다시 읽기(결제한 상품이 빠졌어요) → 주문 상세
  useEffect(() => {
    if (outcome?.result === 'PAID' && outcome.orderNo) {
      // 비회원: 결제한 상품을 브라우저 장바구니에서 빼요 (회원은 서버가 뺐어요)
      const paidSkus: string[] = JSON.parse(sessionStorage.getItem(GUEST_PAID_KEY) ?? '[]')
      if (paidSkus.length) {
        writeGuestCart(readGuestCart().filter((i) => !paidSkus.includes(i.skuCode)))
        sessionStorage.removeItem(GUEST_PAID_KEY)
      }
      void refresh()
      navigate(`/orders/${outcome.orderNo}?paid=1`, { replace: true })
    }
  }, [outcome, navigate, refresh])

  if (error) return <Box title="결제 결과를 확인하지 못했어요" text={error} />
  if (!outcome || outcome.result === 'PAID') return <Box title="결제를 확인하고 있어요" text="잠시만 기다려 주세요…" />
  if (outcome.result === 'PROCESSING') {
    return <Box title="결제를 확인하고 있어요" text={outcome.message ?? ''} hint="이 화면을 닫아도 돼요. 결제가 확인되면 주문 내역에 나와요." orderNo={outcome.orderNo} />
  }
  return <Box title="결제가 끝나지 않았어요" text={outcome.message ?? '다시 시도해 주세요'} orderNo={outcome.orderNo} retry={me ? '/checkout' : '/guest/checkout'} />
}

function Box({ title, text, hint, orderNo, retry }: { title: string; text: string; hint?: string; orderNo?: string | null; retry?: string }) {
  return (
    <section className="result-box">
      <h1>{title}</h1>
      <p>{text}</p>
      {hint && <p className="hint">{hint}</p>}
      <div className="row-buttons">
        {retry && <Link to={retry} className="btn-main">다시 결제하기</Link>}
        {orderNo && <Link to={`/orders/${orderNo}`} className="btn-sub">주문 보기</Link>}
        <Link to="/cart" className="btn-sub">장바구니</Link>
      </div>
    </section>
  )
}
