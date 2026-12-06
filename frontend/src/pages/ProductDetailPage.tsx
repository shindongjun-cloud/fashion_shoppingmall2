import { useEffect, useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router'
import ProductReviews from './ProductReviews'
import { ApiError } from '../api/auth'
import { useCart } from '../cart/CartContext'
import { fetchProduct, formatPrice, NotFoundError, type ProductDetail } from '../api/product'
import NotFoundPage from './NotFoundPage'

// 상품 상세: 사진 · 컬러/사이즈 선택(품절 사이즈는 못 고름) · 수량 · 장바구니 담기 · 실측표 · 상품정보제공고시
// 주소의 ?color=BK 로 컬러를 골라 둔 채 열 수 있어요(장바구니에서 상품을 누를 때)
export default function ProductDetailPage() {
  const { code = '' } = useParams()
  const [params] = useSearchParams()
  const wantColor = params.get('color')
  const { add } = useCart()
  const [qty, setQty] = useState(1)
  const [cartMsg, setCartMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [adding, setAdding] = useState(false)
  const [product, setProduct] = useState<ProductDetail | null>(null)
  const [state, setState] = useState<{ code: string; status: 'ok' | 'notFound' | 'error'; message?: string } | null>(null)
  const [colorCode, setColorCode] = useState<string | null>(null)
  const [sizeCode, setSizeCode] = useState<string | null>(null)
  const [imageIndex, setImageIndex] = useState(0)

  useEffect(() => {
    const ctrl = new AbortController()
    fetchProduct(code, ctrl.signal)
      .then((p) => {
        setProduct(p)
        setColorCode(p.colors.find((c) => c.code === wantColor)?.code ?? p.colors[0]?.code ?? null)
        setSizeCode(null)
        setQty(1)
        setCartMsg(null)
        setImageIndex(0)
        setState({ code, status: 'ok' })
        document.title = `${p.productName} | 패션몰`
      })
      .catch((e: Error) => {
        if (ctrl.signal.aborted) return
        setState({ code, status: e instanceof NotFoundError ? 'notFound' : 'error', message: e.message })
      })
    return () => { ctrl.abort(); document.title = '패션몰' }
  }, [code, wantColor])

  if (state?.code === code && state.status === 'notFound') return <NotFoundPage message="판매 중인 상품이 아니거나 없는 상품이에요" />
  if (state?.code === code && state.status === 'error') return <p className="error">상품을 못 불러왔어요: {state.message}</p>
  if (!product || product.productCode !== code) return <p className="hint">불러오는 중…</p>

  const color = product.colors.find((c) => c.code === colorCode) ?? product.colors[0]
  const image = color?.images[imageIndex] ?? color?.images[0]
  const size = color?.sizes.find((s) => s.sizeCode === sizeCode)

  const addToCart = async () => {
    if (!size) return
    setAdding(true)
    try {
      await add(size.skuCode, qty)
      setCartMsg({ ok: true, text: `${color?.name} / ${size.sizeName} ${qty}개를 담았어요.` })
    } catch (e) {
      setCartMsg({ ok: false, text: e instanceof ApiError ? e.message : '담지 못했어요. 잠시 뒤에 다시 해 주세요' })
    } finally {
      setAdding(false)
    }
  }

  return (
    <article className="detail">
      <nav className="breadcrumb">
        <Link to="/">홈</Link>
        {product.parentCategoryCode && <> › <Link to={`/category/${product.parentCategoryCode}`}>{product.parentCategoryName}</Link></>}
        {' › '}<Link to={`/category/${product.categoryCode}`}>{product.categoryName}</Link>
      </nav>

      <div className="detail-top">
        <div className="gallery">
          <div className="main-image">
            {image && <img src={image.url} alt={image.alt ?? product.productName} />}
            {product.soldOut && <span className="badge">품절</span>}
          </div>
          {image?.credit && (
            <p className="credit">
              Photo by {image.credit.photographerUrl
                ? <a href={image.credit.photographerUrl} target="_blank" rel="noreferrer">{image.credit.photographer}</a>
                : image.credit.photographer}
              {' on '}
              <a href={image.credit.pageUrl ?? 'https://unsplash.com'} target="_blank" rel="noreferrer">{image.credit.source}</a>
            </p>
          )}
          {color && color.images.length > 1 && (
            <div className="thumbs">
              {color.images.map((img, i) => (
                <button key={img.url} type="button" className={i === imageIndex ? 'on' : ''} onClick={() => setImageIndex(i)}>
                  <img src={img.url} alt="" />
                </button>
              ))}
            </div>
          )}
        </div>

        <div className="buy">
          <p className="card-cat">
            {product.categoryName}
            {product.seasonYear && product.seasonName && <> · {product.seasonYear} {product.seasonName}</>}
          </p>
          <h1>{product.productName}</h1>
          <p className="detail-price">{formatPrice(product.price)}</p>

          <h2 className="label">컬러 <span>{color?.name}</span></h2>
          <div className="color-options">
            {product.colors.map((c) => (
              <button key={c.code} type="button" className={c.code === color?.code ? 'on' : ''} title={c.name}
                      onClick={() => { setColorCode(c.code); setSizeCode(null); setImageIndex(0); setCartMsg(null) }}>
                <span style={{ background: c.hex }} />{c.name}
              </button>
            ))}
          </div>

          <h2 className="label">사이즈</h2>
          <div className="size-options">
            {color?.sizes.map((s) => (
              <button key={s.sizeCode} type="button" disabled={s.soldOut} className={s.sizeCode === sizeCode ? 'on' : ''}
                      onClick={() => { setSizeCode(s.sizeCode); setCartMsg(null) }} aria-pressed={s.sizeCode === sizeCode}>
                {s.sizeName}{s.soldOut && <small> 품절</small>}
              </button>
            ))}
          </div>

          <div className="selected">
            {product.soldOut ? '모든 사이즈가 품절이에요'
              : size ? <>선택: {color?.name} / {size.sizeName} <code>{size.skuCode}</code></>
              : '사이즈를 골라 주세요'}
          </div>
          <div className="buy-row">
            <div className="stepper">
              <button type="button" aria-label="하나 빼기" disabled={qty <= 1} onClick={() => setQty(qty - 1)}>−</button>
              <span aria-live="polite">{qty}</span>
              <button type="button" aria-label="하나 더하기" disabled={qty >= product.maxOrderQuantity} onClick={() => setQty(qty + 1)}>+</button>
            </div>
            <button type="button" className="btn-main add-cart" disabled={!size || adding} onClick={addToCart}>
              {adding ? '담는 중…' : '장바구니 담기'}
            </button>
          </div>
          {cartMsg && (
            <p className={cartMsg.ok ? 'cart-added' : 'field-error'}>
              {cartMsg.text}{cartMsg.ok && <> <Link to="/cart">장바구니 보기 ›</Link></>}
            </p>
          )}
          <p className="hint">한 번에 최대 {product.maxOrderQuantity}개까지 주문할 수 있어요(컬러·사이즈 합계).</p>
          {!product.returnable && <p className="warn">⚠️ 교환·반품 제한: {product.returnLimitReason}</p>}
        </div>
      </div>

      {product.description && (
        <section>
          <h2>상품 설명</h2>
          <p className="description">{product.description}</p>
        </section>
      )}

      {product.measurements.rows.length > 0 && (
        <section>
          <h2>실측 사이즈 <small>(cm, 재는 방법에 따라 1~3cm 차이가 날 수 있어요)</small></h2>
          <div className="table-wrap">
            <table>
              <thead>
                <tr><th>항목</th>{product.measurements.sizes.map((s) => <th key={s}>{s}</th>)}</tr>
              </thead>
              <tbody>
                {product.measurements.rows.map((r) => (
                  <tr key={r.item}><th>{r.item}</th>{r.values.map((v, i) => <td key={i}>{v ?? '-'}</td>)}</tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      {product.notices.length > 0 && (
        <section>
          <h2>상품정보제공고시</h2>
          <div className="table-wrap">
            <table className="notice">
              <tbody>
                {product.notices.map((n) => <tr key={n.name}><th>{n.name}</th><td>{n.value}</td></tr>)}
              </tbody>
            </table>
          </div>
        </section>
      )}

      <ProductReviews productCode={product.productCode} />
    </article>
  )
}
