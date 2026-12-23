import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { loadTossPayments, type TossPaymentsWidgets, type WidgetPaymentMethodWidget } from '@tosspayments/tosspayments-sdk'
import { ApiError } from '../api/auth'
import { formatPrice } from '../api/product'
import DeliveryRequestSelect from '../components/DeliveryRequestSelect'
import { formatPhone } from '../components/phone'
import {
  addAddress, createOrder, failPayment, fetchCheckout, startPayment,
  type AddressOption, type CheckoutResponse, type NewAddress,
} from '../api/order'

// 주문서: 고른 상품 → 배송지(배송비) → 구매 조건 확인 → 토스 결제 위젯(카드·토스페이) → 결제하기
// 결제하기를 누르면: 주문 만들기(재고 예약 30분) → 결제 시작(결제 1행) → 토스 결제창 → 성공/실패 주소로 돌아와요
export default function CheckoutPage() {
  const navigate = useNavigate()
  const [data, setData] = useState<CheckoutResponse | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [addressSeq, setAddressSeq] = useState<number | null>(null)
  const [agreed, setAgreed] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [paying, setPaying] = useState(false)
  const [widgetReady, setWidgetReady] = useState(false)
  const [tossAgreed, setTossAgreed] = useState(false)
  const widgetsRef = useRef<TossPaymentsWidgets | null>(null)
  const methodRef = useRef<WidgetPaymentMethodWidget | null>(null)
  const startedRef = useRef(false)
  // 주문 요청 키: 두 번 클릭해도 주문이 하나만 생기게. 배송지를 바꾸면 새 키(금액이 달라질 수 있어서)
  const requestKeyRef = useRef<string>(crypto.randomUUID())
  const [couponId, setCouponId] = useState<number | null>(null)
  const [shipCouponId, setShipCouponId] = useState<number | null>(null)
  const [pointText, setPointText] = useState('')
  // 이번 주문의 배송 요청 (배송지마다 따로. 안 고치면 주소록에 저장된 요청)
  const [requests, setRequests] = useState<Record<number, string>>({})

  const load = () =>
    fetchCheckout()
      .then((d) => {
        setData(d)
        setAddressSeq((cur) => cur ?? d.checkout.addresses[0]?.addressSeq ?? null)
      })
      .catch((e) => {
        if (e instanceof ApiError && e.message === 'LOGIN') navigate('/login?next=/checkout', { replace: true })
        else setLoadError('주문서를 불러오지 못했어요. 새로고침해 주세요')
      })

  // 처음 한 번 불러오기 (load는 화면 상태를 바꾸는 비동기 함수라 effect 안에서 then으로만 상태를 바꿔요)
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { load() }, [])

  const c = data?.checkout
  const address = c?.addresses.find((a) => a.addressSeq === addressSeq) ?? null
  const deliveryRequest = address ? requests[address.addressSeq] ?? address.deliveryRequest ?? '' : ''
  const shipping = address?.shipping
  const coupon = c?.benefits.coupons.find((x) => x.couponIssueId === couponId && x.usable) ?? null
  const couponDiscount = coupon?.discount ?? 0
  // 적립금: 10P 단위, 보유·상한(상품 − 쿠폰 − 100원, 그리고 (상품 − 쿠폰)의 비율 %) 안으로 맞춰요 (BN-101, 서버와 같은 계산)
  const pointBase = c ? c.itemsTotal - couponDiscount : 0
  const pointRule = c ? Math.max(0, Math.floor(Math.min(pointBase - 100, Math.floor(pointBase * c.benefits.pointRate / 100)) / 10) * 10) : 0
  const pointCap = c ? Math.min(Math.floor(c.benefits.pointBalance / 10) * 10, pointRule) : 0   // 보유도 10P 단위로 내려요
  const pointUse = c && !c.benefits.pointNote ? Math.min(pointCap, Math.floor((Number(pointText) || 0) / 10) * 10) : 0
  const shipCoupon = c?.benefits.shippingCoupons.find((x) => x.couponIssueId === shipCouponId && x.usable) ?? null
  // 배송비 쿠폰은 기본 배송비까지만 (제주·도서산간 추가비는 그대로)
  const shippingDiscount = shipCoupon && shipping ? Math.min(shipCoupon.discount, shipping.baseFee) : 0
  const total = c && shipping ? c.itemsTotal - couponDiscount - pointUse + shipping.baseFee + shipping.surchargeFee - shippingDiscount : 0
  const canOrder = !!c && c.problems.length === 0 && !!address && !!shipping?.available

  // 토스 결제 위젯은 한 번만 그려요 (개발 모드에서 effect가 두 번 도는 것을 ref로 막아요)
  useEffect(() => {
    if (!data || !canOrder || startedRef.current || data.paymentConfigProblem) return
    startedRef.current = true
    ;(async () => {
      const toss = await loadTossPayments(data.tossClientKey)
      const widgets = toss.widgets({ customerKey: data.checkout.pgCustomerKey })
      await widgets.setAmount({ currency: 'KRW', value: total })
      const [method, agreement] = await Promise.all([
        widgets.renderPaymentMethods({ selector: '#payment-method' }),
        widgets.renderAgreement({ selector: '#payment-agreement' }),
      ])
      agreement.on('agreementStatusChange', (s) => setTossAgreed(s.agreedRequiredTerms))
      widgetsRef.current = widgets
      methodRef.current = method
      setTossAgreed(true)   // 토스 약관은 기본으로 동의된 상태로 그려져요 (바꾸면 위 이벤트가 알려 줘요)
      setWidgetReady(true)
    })().catch((e) => {
      console.error('토스 위젯을 그리지 못했어요', e)
      setError('결제 화면을 불러오지 못했어요. 새로고침해 주세요')
    })
  }, [data, canOrder, total])

  // 배송지가 바뀌어 배송비가 달라지면 위젯 금액도 맞춰요
  useEffect(() => {
    if (widgetReady && total > 0) void widgetsRef.current?.setAmount({ currency: 'KRW', value: total })
  }, [widgetReady, total])

  const chooseAddress = (seq: number) => {
    setAddressSeq(seq)
    requestKeyRef.current = crypto.randomUUID()
  }

  async function pay() {
    if (!c || !address || !widgetsRef.current || !methodRef.current) return
    setPaying(true)
    setError(null)
    let pgOrderNo: string | null = null
    try {
      const selected = await methodRef.current.getSelectedPaymentMethod()
      const order = await createOrder({
        requestKey: requestKeyRef.current, addressSeq: address.addressSeq, purchaseTermsId: c.purchaseTerms.termsId,
        purchaseAgreed: agreed, expectedAmount: total, couponIssueId: coupon?.couponIssueId ?? null, pointUse,
        shippingCouponIssueId: shippingDiscount > 0 ? shipCoupon?.couponIssueId ?? null : null, deliveryRequest: deliveryRequest.trim(),
      })
      const started = await startPayment(order.orderNo, selected.code, tossAgreed)
      pgOrderNo = started.pgOrderNo
      await widgetsRef.current.setAmount({ currency: 'KRW', value: started.amount })
      await widgetsRef.current.requestPayment({
        orderId: started.pgOrderNo,
        orderName: started.orderName,
        customerName: c.ordererName,
        successUrl: `${window.location.origin}/payment/success`,
        failUrl: `${window.location.origin}/payment/fail`,
      })
      // 여기까지 오면 토스 결제창으로 이동 중이에요
    } catch (e) {
      if (e instanceof ApiError) {
        setError(e.problems.join(' / '))
      } else {
        // 결제창을 닫았거나(USER_CANCEL) 위젯 오류. 이 결제 시도를 "포기"로 기록해 두고 다시 결제할 수 있게 해요
        const code = (e as { code?: string }).code ?? null
        const message = e instanceof Error ? e.message : null
        if (pgOrderNo) {
          const out = await failPayment(pgOrderNo, code ?? 'USER_CANCEL', message).catch(() => null)
          // 위젯 입력 확인(예: "카드 결제 정보를 선택해주세요.")은 토스 SDK 문구를 그대로 보여 줘요 (주소창 값이 아니라 SDK가 만든 문구)
          setError(code === 'USER_CANCEL' ? '결제를 취소했어요. 다시 결제하려면 결제하기를 눌러 주세요'
            : code?.startsWith('NEED_') && message ? message : out?.message ?? message ?? '결제를 시작하지 못했어요')
        } else {
          setError(message ?? '결제를 시작하지 못했어요')
        }
      }
      setPaying(false)
    }
  }

  if (loadError) return <div className="form-error"><p>{loadError}</p></div>
  if (!data || !c) return <p className="hint">불러오는 중…</p>

  return (
    <section className="checkout">
      <h1>주문서</h1>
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
          <p className="checkout-orderer">{c.ordererName} · {c.ordererPhone} · {c.ordererEmail}</p>

          <h2>배송지</h2>
          {c.addresses.length > 0 && (
            <div className="address-options">
              {c.addresses.map((a) => <AddressRadio key={a.addressSeq} a={a} checked={a.addressSeq === addressSeq} onChange={() => chooseAddress(a.addressSeq)} />)}
            </div>
          )}
          {address && (
            <div className="checkout-request">
              <span>배송 요청 사항</span>
              <DeliveryRequestSelect key={address.addressSeq} value={deliveryRequest}
                                     onChange={(v) => { setRequests((r) => ({ ...r, [address.addressSeq]: v })); requestKeyRef.current = crypto.randomUUID() }} />
            </div>
          )}
          <AddressForm first={c.addresses.length === 0} onAdded={(seq) => { chooseAddress(seq); load() }} />

          <h2>할인 · 적립금</h2>
          <div className="benefit-box">
            <label>쿠폰
              <select value={couponId ?? ''} onChange={(e) => { setCouponId(e.target.value ? Number(e.target.value) : null); requestKeyRef.current = crypto.randomUUID() }}>
                <option value="">{c.benefits.coupons.some((x) => x.usable) ? '쿠폰을 고르세요' : '쓸 수 있는 쿠폰이 없어요'}</option>
                {c.benefits.coupons.map((x) => (
                  <option key={x.couponIssueId} value={x.couponIssueId} disabled={!x.usable}>
                    {x.name} · {x.usable ? `-${formatPrice(x.discount)}` : x.reason} (~{x.expiresAt.slice(0, 10)})
                  </option>
                ))}
              </select>
            </label>
            {coupon && <p className="hint small">{coupon.condition}</p>}
            {c.benefits.shippingCoupons.length > 0 && (
              <label>배송비 쿠폰
                <select value={shipCouponId ?? ''} onChange={(e) => { setShipCouponId(e.target.value ? Number(e.target.value) : null); requestKeyRef.current = crypto.randomUUID() }}>
                  <option value="">{c.benefits.shippingCoupons.some((x) => x.usable) ? '배송비 쿠폰을 고르세요' : '쓸 수 있는 배송비 쿠폰이 없어요'}</option>
                  {c.benefits.shippingCoupons.map((x) => (
                    <option key={x.couponIssueId} value={x.couponIssueId} disabled={!x.usable}>
                      {x.name} · {x.usable ? `-${formatPrice(x.discount)}` : x.reason} (~{x.expiresAt.slice(0, 10)})
                    </option>
                  ))}
                </select>
              </label>
            )}
            <label>적립금 <small>(보유 {c.benefits.pointBalance.toLocaleString()}P)</small>
              <span className="point-input">
                <input type="number" min={0} step={10} value={pointText} disabled={!!c.benefits.pointNote}
                  onChange={(e) => { setPointText(e.target.value); requestKeyRef.current = crypto.randomUUID() }} />
                <button type="button" className="btn-sub small" disabled={!!c.benefits.pointNote}
                  onClick={() => { setPointText(String(pointCap)); requestKeyRef.current = crypto.randomUUID() }}>모두 사용</button>
              </span>
            </label>
            {c.benefits.pointNote ? <p className="hint small">{c.benefits.pointNote}</p>
              : Number(pointText) !== pointUse && pointText !== '' ? <p className="hint small">10P 단위로, 최대 {pointCap.toLocaleString()}P까지 쓸 수 있어서 {pointUse.toLocaleString()}P를 써요.</p>
              : c.benefits.pointRate < 100 && c.problems.length === 0 && <p className="hint small">이 주문은 상품 금액(쿠폰 할인 뒤)의 {c.benefits.pointRate}%인 최대 {pointRule.toLocaleString()}P까지 쓸 수 있어요.</p>}
          </div>

          <h2>결제 수단</h2>
          {data.paymentConfigProblem ? (
            <div className="form-error"><p>결제를 준비하지 못했어요: {data.paymentConfigProblem}</p></div>
          ) : !canOrder ? (
            <p className="hint">배송지를 고르면 결제 수단이 나와요.</p>
          ) : null}
          <div id="payment-method" />
          <div id="payment-agreement" />
          <p className="hint small">이 쇼핑몰은 카드와 토스페이만 받아요. (토스 테스트 결제라 실제로 돈이 나가지 않아요)</p>
        </div>

        <aside className="cart-summary">
          <h2>결제 금액</h2>
          <dl>
            <dt>상품 금액</dt><dd>{formatPrice(c.itemsTotal)}</dd>
            <dt>배송비</dt><dd>{shipping ? (shipping.baseFee === 0 ? '무료' : formatPrice(shipping.baseFee)) : '-'}</dd>
            {shipping && shipping.surchargeFee > 0 && (<><dt>{shipping.zoneType === 'JEJU' ? '제주' : '도서산간'} 추가 배송비</dt><dd>{formatPrice(shipping.surchargeFee)}</dd></>)}
            {couponDiscount > 0 && <><dt>쿠폰 할인</dt><dd className="minus">-{formatPrice(couponDiscount)}</dd></>}
            {pointUse > 0 && <><dt>적립금 사용</dt><dd className="minus">-{formatPrice(pointUse)}</dd></>}
            {shippingDiscount > 0 && <><dt>배송비 쿠폰</dt><dd className="minus">-{formatPrice(shippingDiscount)}</dd></>}
          </dl>
          {shipping && shipping.baseFee > 0 && (
            <p className="hint small">{formatPrice(shipping.freeThreshold)} 이상 사면 기본 배송비가 무료예요.</p>
          )}
          <p className="cart-total"><span>합계</span><strong>{formatPrice(total)}</strong></p>

          <p className="hint small">구매 확정되면 실결제 금액의 1%({Math.floor((c.itemsTotal - couponDiscount - pointUse) / 100).toLocaleString()}P 안팎)를 적립해 드려요.</p>
          <p className="hint small">배송 완료 7일 뒤 자동으로 구매 확정돼요. 교환·반품은 그 전에 신청해 주세요.</p>
          <details className="terms-box">
            <summary>{c.purchaseTerms.title}</summary>
            <p>{c.purchaseTerms.content}</p>
          </details>
          <label className="check">
            <input type="checkbox" checked={agreed} onChange={(e) => setAgreed(e.target.checked)} />
            주문할 상품·가격·배송비·환불 조건을 확인했고 구매에 동의해요 (필수)
          </label>
          {error && <div className="form-error"><p>{error}</p></div>}
          <button type="button" className="btn-main pay-button"
                  disabled={!canOrder || !agreed || !widgetReady || !tossAgreed || paying}
                  onClick={pay}>
            {paying ? '결제창 여는 중…' : `${formatPrice(total)} 결제하기`}
          </button>
          {!tossAgreed && widgetReady && <p className="hint small">결제 서비스 약관에 동의해 주세요.</p>}
          <p className="hint small">주문하면 재고를 30분 동안 잡아 둬요. 그 안에 결제하지 않으면 주문이 자동으로 닫혀요.</p>
        </aside>
      </div>
    </section>
  )
}

function AddressRadio({ a, checked, onChange }: { a: AddressOption; checked: boolean; onChange: () => void }) {
  return (
    <label className={`address-option${checked ? ' on' : ''}`}>
      <input type="radio" name="address" checked={checked} onChange={onChange} />
      <span>
        <strong>{a.alias ?? '배송지'}{a.isDefault && <em className="addr-badge">기본</em>}</strong>
        <span>{a.recipientName} · {a.recipientPhone}</span>
        <span>({a.zipCode}) {a.roadAddress} {a.detailAddress}</span>
        {a.shipping.zoneType === 'JEJU' && <span className="warn">제주 추가 배송비 {formatPrice(a.shipping.surchargeFee)}</span>}
        {a.shipping.zoneType === 'REMOTE' && <span className="warn">도서산간 추가 배송비 {formatPrice(a.shipping.surchargeFee)}</span>}
        {!a.shipping.available && <span className="bad">배송할 수 없는 지역이에요</span>}
      </span>
    </label>
  )
}

const EMPTY: NewAddress = { alias: '', recipientName: '', recipientPhone: '', zipCode: '', roadAddress: '', detailAddress: '', deliveryRequest: '', isDefault: false }

// 배송지 추가 (주소 검색은 다음 단계: 지금은 우편번호·도로명 주소를 직접 적어요)
function AddressForm({ first, onAdded }: { first: boolean; onAdded: (seq: number) => void }) {
  const [open, setOpen] = useState(first)
  const [f, setF] = useState<NewAddress>(EMPTY)
  const [problems, setProblems] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const set = (k: keyof NewAddress) => (e: React.ChangeEvent<HTMLInputElement>) =>
    setF({ ...f, [k]: e.target.type === 'checkbox' ? e.target.checked : k === 'recipientPhone' ? formatPhone(e.target.value) : e.target.value })

  if (!open) return <button type="button" className="link" onClick={() => setOpen(true)}>+ 새 배송지 추가</button>
  return (
    <form className="address-form" onSubmit={async (e) => {
      e.preventDefault()
      setBusy(true)
      setProblems([])
      try {
        const r = await addAddress(f)
        setF(EMPTY)
        setOpen(false)
        onAdded(r.addressSeq)
      } catch (err) {
        setProblems(err instanceof ApiError ? err.problems : ['저장하지 못했어요'])
      } finally {
        setBusy(false)
      }
    }}>
      <div className="grid-2">
        <label>받는 사람<input value={f.recipientName} onChange={set('recipientName')} autoComplete="name" required /></label>
        <label>연락처<input value={f.recipientPhone} onChange={set('recipientPhone')} inputMode="tel" maxLength={13} placeholder="숫자만 입력해도 돼요" required /></label>
        <label>우편번호<input value={f.zipCode} onChange={set('zipCode')} inputMode="numeric" maxLength={5} placeholder="5자리" required /></label>
        <label>별칭<input value={f.alias} onChange={set('alias')} placeholder="집, 회사" /></label>
      </div>
      <label>도로명 주소<input value={f.roadAddress} onChange={set('roadAddress')} required /></label>
      <label>상세 주소<input value={f.detailAddress} onChange={set('detailAddress')} placeholder="101동 202호" required /></label>
      <div className="field-label">배송 요청 사항 (이 배송지에 저장)
        <DeliveryRequestSelect value={f.deliveryRequest} onChange={(v) => setF({ ...f, deliveryRequest: v })} />
      </div>
      <label className="check"><input type="checkbox" checked={f.isDefault} onChange={set('isDefault')} /> 기본 배송지로</label>
      {problems.length > 0 && <div className="form-error">{problems.map((p) => <p key={p}>{p}</p>)}</div>}
      <div className="row-buttons">
        <button type="submit" className="btn-sub" disabled={busy}>배송지 저장</button>
        {!first && <button type="button" className="link" onClick={() => setOpen(false)}>닫기</button>}
      </div>
    </form>
  )
}
