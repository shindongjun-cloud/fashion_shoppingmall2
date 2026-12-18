import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, Navigate } from 'react-router'
import { ANONYMOUS, loadTossPayments, type TossPaymentsWidgets, type WidgetPaymentMethodWidget } from '@tosspayments/tosspayments-sdk'
import { ApiError } from '../api/auth'
import { readGuestCart } from '../api/cart'
import { formatPrice } from '../api/product'
import DeliveryRequestSelect from '../components/DeliveryRequestSelect'
import { formatPhone } from '../components/phone'
import {
  createGuestOrder, failPayment, fetchGuestCheckout, GUEST_PAID_KEY, startPayment,
  type GuestCheckoutResponse, type GuestOrderForm,
} from '../api/order'
import { useAuth } from '../auth/AuthContext'

const EMPTY: GuestOrderForm = {
  ordererName: '', ordererPhone: '', ordererEmail: '', lookupPassword: '', lookupPasswordConfirm: '',
  recipientName: '', recipientPhone: '', zipCode: '', roadAddress: '', detailAddress: '', deliveryRequest: '',
}

// 비회원 주문서: 브라우저 장바구니에서 고른 상품 → 주문자·조회 비밀번호 → 배송지(우편번호로 배송비) → 약관 2개·성인 확인 → 토스(익명) 결제
// 쿠폰·적립금은 회원만 써요. 주문번호와 조회 비밀번호로 "비회원 주문 조회"에서 주문을 볼 수 있어요
export default function GuestCheckoutPage() {
  const { me } = useAuth()
  const [items] = useState(() => readGuestCart().filter((i) => i.selected))
  const [data, setData] = useState<GuestCheckoutResponse | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [f, setF] = useState<GuestOrderForm>(EMPTY)
  const [sameAsOrderer, setSameAsOrderer] = useState(true)
  const [agreePurchase, setAgreePurchase] = useState(false)
  const [agreePrivacy, setAgreePrivacy] = useState(false)
  const [adult, setAdult] = useState(false)
  const [problems, setProblems] = useState<string[]>([])
  const [paying, setPaying] = useState(false)
  const [widgetReady, setWidgetReady] = useState(false)
  const [tossAgreed, setTossAgreed] = useState(false)
  const widgetsRef = useRef<TossPaymentsWidgets | null>(null)
  const methodRef = useRef<WidgetPaymentMethodWidget | null>(null)
  const startedRef = useRef(false)
  const requestKeyRef = useRef<string>(crypto.randomUUID())

  // 우편번호가 5자리가 되면 그 지역 배송비로 다시 계산 (제주·도서산간·배송 불가)
  const quoteZip = /^\d{5}$/.test(f.zipCode) ? f.zipCode : ''
  const load = useCallback((zip: string) => {
    fetchGuestCheckout(items, zip).then((d) => { setData(d); requestKeyRef.current = crypto.randomUUID() })
      .catch((e) => setLoadError(e instanceof ApiError ? e.message : '주문서를 불러오지 못했어요. 새로고침해 주세요'))
  }, [items])
  useEffect(() => { if (items.length) load(quoteZip) }, [items, quoteZip, load])

  const c = data?.checkout
  const shipping = c?.shipping
  const total = c && shipping ? c.itemsTotal + shipping.baseFee + shipping.surchargeFee : 0
  const canOrder = !!c && c.problems.length === 0 && !!shipping?.available

  useEffect(() => {
    if (!data || !canOrder || startedRef.current || data.paymentConfigProblem) return
    startedRef.current = true
    ;(async () => {
      const toss = await loadTossPayments(data.tossClientKey)
      const widgets = toss.widgets({ customerKey: ANONYMOUS })   // 비회원: 토스 "익명" 결제 (저장된 결제 수단 없음)
      await widgets.setAmount({ currency: 'KRW', value: total })
      const [method, agreement] = await Promise.all([
        widgets.renderPaymentMethods({ selector: '#payment-method' }),
        widgets.renderAgreement({ selector: '#payment-agreement' }),
      ])
      agreement.on('agreementStatusChange', (s) => setTossAgreed(s.agreedRequiredTerms))
      widgetsRef.current = widgets
      methodRef.current = method
      setTossAgreed(true)
      setWidgetReady(true)
    })().catch((e) => {
      console.error('토스 위젯을 그리지 못했어요', e)
      setProblems(['결제 화면을 불러오지 못했어요. 새로고침해 주세요'])
    })
  }, [data, canOrder, total])

  useEffect(() => {
    if (widgetReady && total > 0) void widgetsRef.current?.setAmount({ currency: 'KRW', value: total })
  }, [widgetReady, total])

  if (me) return <Navigate to="/checkout" replace />
  if (items.length === 0) {
    return (
      <section className="result-box">
        <h1>주문할 상품이 없어요</h1>
        <p>장바구니에서 주문할 상품을 골라 주세요.</p>
        <div className="row-buttons"><Link to="/cart" className="btn-main">장바구니</Link></div>
      </section>
    )
  }
  if (loadError) return <div className="form-error"><p>{loadError}</p></div>
  if (!data || !c || !shipping) return <p className="hint">불러오는 중…</p>

  const set = (k: keyof GuestOrderForm) => (e: React.ChangeEvent<HTMLInputElement>) => {
    setF({ ...f, [k]: k === 'ordererPhone' || k === 'recipientPhone' ? formatPhone(e.target.value) : e.target.value })
    requestKeyRef.current = crypto.randomUUID()
  }
  const form = sameAsOrderer ? { ...f, recipientName: f.ordererName, recipientPhone: f.ordererPhone } : f

  async function pay() {
    if (!c || !widgetsRef.current || !methodRef.current) return
    setPaying(true)
    setProblems([])
    let pgOrderNo: string | null = null
    try {
      const selected = await methodRef.current.getSelectedPaymentMethod()
      const order = await createGuestOrder({
        ...form, requestKey: requestKeyRef.current, items, purchaseTermsId: c.purchaseTerms.termsId, purchaseAgreed: agreePurchase,
        privacyTermsId: c.privacyTerms.termsId, privacyAgreed: agreePrivacy, adultConfirmed: adult, expectedAmount: total,
      })
      sessionStorage.setItem(GUEST_PAID_KEY, JSON.stringify(c.lines.map((l) => l.skuCode)))
      const started = await startPayment(order.orderNo, selected.code, tossAgreed)
      pgOrderNo = started.pgOrderNo
      await widgetsRef.current.setAmount({ currency: 'KRW', value: started.amount })
      await widgetsRef.current.requestPayment({
        orderId: started.pgOrderNo,
        orderName: started.orderName,
        customerName: form.ordererName,
        customerEmail: form.ordererEmail,
        successUrl: `${window.location.origin}/payment/success`,
        failUrl: `${window.location.origin}/payment/fail`,
      })
    } catch (e) {
      if (e instanceof ApiError) {
        setProblems(e.problems)
      } else {
        const code = (e as { code?: string }).code ?? null
        const message = e instanceof Error ? e.message : null
        if (pgOrderNo) {
          const out = await failPayment(pgOrderNo, code ?? 'USER_CANCEL', message).catch(() => null)
          setProblems([code === 'USER_CANCEL' ? '결제를 취소했어요. 다시 결제하려면 결제하기를 눌러 주세요'
            : code?.startsWith('NEED_') && message ? message : out?.message ?? message ?? '결제를 시작하지 못했어요'])
          // 결제창을 닫으면 이 주문은 결제 대기로 남아요(30분 뒤 자동으로 닫혀요). 다시 누르면 새 주문을 만들어요
          requestKeyRef.current = crypto.randomUUID()
        } else {
          setProblems([message ?? '결제를 시작하지 못했어요'])
        }
      }
      setPaying(false)
    }
  }

  return (
    <section className="checkout">
      <h1>비회원 주문서</h1>
      <p className="hint">회원이면 <Link to="/login?next=/checkout">로그인</Link>하고 주문하면 쿠폰·적립금을 쓸 수 있어요.</p>
      {c.problems.length > 0 && (
        <div className="form-error">
          {c.problems.map((p) => <p key={p}>{p}</p>)}
          <p><Link to="/cart">장바구니로 돌아가기</Link></p>
        </div>
      )}

      <div className="checkout-body">
        <div className="checkout-main">
          <h2>주문 상품 ({c.itemCount}개)</h2>
          <ul className="checkout-lines">
            {c.lines.map((l) => (
              <li key={l.skuCode}>
                {l.imageUrl ? <img src={l.imageUrl} alt="" /> : <span className="thumb-empty" />}
                <div>
                  <p className="cart-name">{l.productName}</p>
                  <p className="cart-option">{l.colorName} / {l.sizeName} · {l.quantity}개</p>
                </div>
                <strong>{formatPrice(l.lineTotal)}</strong>
              </li>
            ))}
          </ul>

          <h2>주문자</h2>
          <div className="address-form">
            <div className="grid-2">
              <label>이름<input value={f.ordererName} onChange={set('ordererName')} autoComplete="name" maxLength={30} /></label>
              <label>휴대폰<input value={f.ordererPhone} onChange={set('ordererPhone')} inputMode="tel" maxLength={13} placeholder="숫자만 입력해도 돼요" autoComplete="tel" /></label>
            </div>
            <label>이메일 <small className="muted">(주문 확인·배송 안내를 보내요)</small>
              <input type="email" value={f.ordererEmail} onChange={set('ordererEmail')} autoComplete="email" /></label>
            <div className="grid-2">
              <label>주문 조회 비밀번호<input type="password" value={f.lookupPassword} onChange={set('lookupPassword')} autoComplete="new-password" maxLength={20} /></label>
              <label>비밀번호 확인<input type="password" value={f.lookupPasswordConfirm} onChange={set('lookupPasswordConfirm')} autoComplete="new-password" maxLength={20} /></label>
            </div>
            <p className="hint small">영문과 숫자를 섞어 8~20자. 주문번호와 이 비밀번호로 주문을 조회·취소·반품해요. 5번 틀리면 30분 동안 잠겨요.</p>
          </div>

          <h2>배송지</h2>
          <div className="address-form">
            <label className="check"><input type="checkbox" checked={sameAsOrderer} onChange={(e) => setSameAsOrderer(e.target.checked)} /> 주문자와 같아요</label>
            {!sameAsOrderer && (
              <div className="grid-2">
                <label>받는 사람<input value={f.recipientName} onChange={set('recipientName')} maxLength={30} /></label>
                <label>연락처<input value={f.recipientPhone} onChange={set('recipientPhone')} inputMode="tel" maxLength={13} placeholder="숫자만 입력해도 돼요" /></label>
              </div>
            )}
            <div className="grid-2">
              <label>우편번호<input value={f.zipCode} onChange={set('zipCode')} inputMode="numeric" maxLength={5} placeholder="5자리" /></label>
              <span />
            </div>
            <label>도로명 주소<input value={f.roadAddress} onChange={set('roadAddress')} /></label>
            <label>상세 주소<input value={f.detailAddress} onChange={set('detailAddress')} placeholder="101동 202호" /></label>
            <div className="field-label">배송 요청 사항
              <DeliveryRequestSelect value={f.deliveryRequest} onChange={(v) => { setF({ ...f, deliveryRequest: v }); requestKeyRef.current = crypto.randomUUID() }} />
            </div>
            {shipping.zoneType === 'JEJU' && <p className="warn">제주 추가 배송비 {formatPrice(shipping.surchargeFee)}</p>}
            {shipping.zoneType === 'REMOTE' && <p className="warn">도서산간 추가 배송비 {formatPrice(shipping.surchargeFee)}</p>}
            {!shipping.available && <p className="bad">배송할 수 없는 지역이에요</p>}
          </div>

          <h2>결제 수단</h2>
          {data.paymentConfigProblem ? (
            <div className="form-error"><p>결제를 준비하지 못했어요: {data.paymentConfigProblem}</p></div>
          ) : null}
          <div id="payment-method" />
          <div id="payment-agreement" />
          <p className="hint small">카드와 토스페이만 받아요. (토스 테스트 결제라 실제로 돈이 나가지 않아요)</p>
        </div>

        <aside className="cart-summary">
          <h2>결제 금액</h2>
          <dl>
            <dt>상품 금액</dt><dd>{formatPrice(c.itemsTotal)}</dd>
            <dt>배송비</dt><dd>{shipping.baseFee === 0 ? '무료' : formatPrice(shipping.baseFee)}</dd>
            {shipping.surchargeFee > 0 && (<><dt>{shipping.zoneType === 'JEJU' ? '제주' : '도서산간'} 추가 배송비</dt><dd>{formatPrice(shipping.surchargeFee)}</dd></>)}
          </dl>
          {shipping.baseFee > 0 && <p className="hint small">{formatPrice(shipping.freeThreshold)} 이상 사면 기본 배송비가 무료예요.</p>}
          {!quoteZip && <p className="hint small">우편번호를 넣으면 지역 추가 배송비까지 계산해요.</p>}
          <p className="cart-total"><span>합계</span><strong>{formatPrice(total)}</strong></p>

          <details className="terms-box">
            <summary>{c.privacyTerms.title}</summary>
            <p>{c.privacyTerms.content}</p>
          </details>
          <label className="check">
            <input type="checkbox" checked={agreePrivacy} onChange={(e) => setAgreePrivacy(e.target.checked)} />
            비회원 주문 개인정보 수집·이용에 동의해요 (필수)
          </label>
          <details className="terms-box">
            <summary>{c.purchaseTerms.title}</summary>
            <p>{c.purchaseTerms.content}</p>
          </details>
          <label className="check">
            <input type="checkbox" checked={agreePurchase} onChange={(e) => setAgreePurchase(e.target.checked)} />
            주문할 상품·가격·배송비·환불 조건을 확인했고 구매에 동의해요 (필수)
          </label>
          <label className="check">
            <input type="checkbox" checked={adult} onChange={(e) => setAdult(e.target.checked)} />
            만 19세 이상이에요 (필수)
          </label>
          {problems.length > 0 && <div className="form-error">{problems.map((p) => <p key={p}>{p}</p>)}</div>}
          <button type="button" className="btn-main pay-button"
                  disabled={!canOrder || !agreePurchase || !agreePrivacy || !adult || !widgetReady || !tossAgreed || paying}
                  onClick={pay}>
            {paying ? '결제창 여는 중…' : `${formatPrice(total)} 결제하기`}
          </button>
          {!tossAgreed && widgetReady && <p className="hint small">결제 서비스 약관에 동의해 주세요.</p>}
          <p className="hint small">주문하면 재고를 30분 동안 잡아 둬요. 결제가 끝나면 주문번호가 화면에 나와요. 조회할 때 필요하니 꼭 적어 두세요.</p>
        </aside>
      </div>
    </section>
  )
}
