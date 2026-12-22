import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import ProductReviews from './ProductReviews'
import ProductJsonLd from './ProductJsonLd'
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
  const navigate = useNavigate()
  const [qty, setQty] = useState(1)
  const [cartMsg, setCartMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [adding, setAdding] = useState(false)
  const [product, setProduct] = useState<ProductDetail | null>(null)
  const [state, setState] = useState<{ code: string; status: 'ok' | 'notFound' | 'error'; message?: string } | null>(null)
  const [colorCode, setColorCode] = useState<string | null>(null)
  const [sizeCode, setSizeCode] = useState<string | null>(null)
  const [imageIndex, setImageIndex] = useState(0)
  const [rating, setRating] = useState<{ code: string; count: number; average: number } | null>(null)
  const onSummary = useCallback((r: { count: number; average: number }) => setRating({ code, ...r }), [code])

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
        document.title = `${p.productName} | SLOW ARCHIVE`
      })
      .catch((e: Error) => {
        if (ctrl.signal.aborted) return
        setState({ code, status: e instanceof NotFoundError ? 'notFound' : 'error', message: e.message })
      })
    return () => { ctrl.abort(); document.title = 'SLOW ARCHIVE' }
  }, [code, wantColor])

  if (state?.code === code && state.status === 'notFound') return <NotFoundPage message="판매 중인 상품이 아니거나 없는 상품이에요" />
  if (state?.code === code && state.status === 'error') return <p className="error">상품을 못 불러왔어요: {state.message}</p>
  if (!product || product.productCode !== code) return <p className="hint">불러오는 중…</p>

  const color = product.colors.find((c) => c.code === colorCode) ?? product.colors[0]
  const image = color?.images[imageIndex] ?? color?.images[0]
  const size = color?.sizes.find((s) => s.sizeCode === sizeCode)

  const addToCart = async (then?: 'cart') => {
    if (!size) { setCartMsg({ ok: false, text: '사이즈를 골라 주세요' }); return }
    setAdding(true)
    try {
      await add(size.skuCode, qty)
      if (then === 'cart') { navigate('/cart'); return }
      setCartMsg({ ok: true, text: `${color?.name} / ${size.sizeName} ${qty}개를 담았어요.` })
    } catch (e) {
      setCartMsg({ ok: false, text: e instanceof ApiError ? e.message : '담지 못했어요. 잠시 뒤에 다시 해 주세요' })
    } finally {
      setAdding(false)
    }
  }
  const images = color?.images ?? []

  return (
    <article className="pd">
      <ProductJsonLd product={product} rating={rating?.code === code ? rating : null} />
      <nav className="pd-crumb">
        <Link to="/">HOME</Link>
        {product.parentCategoryCode && <><span>›</span><Link to={`/category/${product.parentCategoryCode}`}>{product.parentCategoryName}</Link></>}
        <span>›</span><Link to={`/category/${product.categoryCode}`}>{product.categoryName}</Link>
      </nav>

      <div className="pd-top">
        <div className="pd-gallery">
          {images.length > 1 && (
            <div className="pd-thumbs">
              {images.map((img, i) => (
                <button key={img.url} type="button" className={i === imageIndex ? 'on' : ''} aria-label={`${i + 1}번째 사진`} onClick={() => setImageIndex(i)}>
                  <img src={img.url} alt="" />
                </button>
              ))}
            </div>
          )}
          <div className="pd-main">
            {image && <img src={image.url} alt={image.alt ?? product.productName} />}
            {product.soldOut && <span className="tile-badge">SOLD OUT</span>}
            {images.length > 1 && <>
              <button type="button" className="pd-nav prev" aria-label="이전 사진" onClick={() => setImageIndex((imageIndex - 1 + images.length) % images.length)}>‹</button>
              <button type="button" className="pd-nav next" aria-label="다음 사진" onClick={() => setImageIndex((imageIndex + 1) % images.length)}>›</button>
              <span className="pd-count">{imageIndex + 1} / {images.length}</span>
            </>}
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
        </div>

        <div className="pd-buy">
          <p className="pd-brand">SLOW ARCHIVE</p>
          <h1>{product.productName}</h1>
          {product.promotion && product.listPrice > product.price ? <>
            <p className="pd-price">
              <span className="sale-rate">{product.promotion.rate}%</span> {formatPrice(product.price)} <s className="list-price">{formatPrice(product.listPrice)}</s>
            </p>
            <p className="pd-promo">
              <b>{product.promotion.name}</b>{product.promotion.text && ` · ${product.promotion.text}`}
              <span> · {product.promotion.endAt.slice(5, 10).replace('-', '/')} {product.promotion.endAt.slice(11, 16)}까지</span>
            </p>
          </> : <p className="pd-price">{formatPrice(product.price)}</p>}
          {product.description && <p className="pd-desc">{product.description.split('\n')[0]}</p>}

          <div className="pd-opt">
            <span className="pd-label">COLOR <em>{color?.name}</em></span>
            <div className="pd-colors">
              {product.colors.map((c) => (
                <button key={c.code} type="button" className={c.code === color?.code ? 'on' : ''} title={c.name} aria-label={c.name}
                        onClick={() => { setColorCode(c.code); setSizeCode(null); setImageIndex(0); setCartMsg(null) }}>
                  {c.images[0] ? <img src={c.images[0].url} alt="" /> : <span style={{ background: c.hex }} />}
                </button>
              ))}
            </div>
          </div>

          <div className="pd-opt">
            <span className="pd-label">SIZE</span>
            <div className="pd-sizes">
              {color?.sizes.map((s) => (
                <button key={s.sizeCode} type="button" disabled={s.soldOut} className={s.sizeCode === sizeCode ? 'on' : ''}
                        onClick={() => { setSizeCode(s.sizeCode); setCartMsg(null) }} aria-pressed={s.sizeCode === sizeCode}>
                  {s.sizeName}
                </button>
              ))}
            </div>
            {product.measurements.rows.length > 0 && <a href="#pd-size" className="pd-guide">사이즈 가이드</a>}
          </div>

          <div className="pd-opt">
            <span className="pd-label">수량</span>
            <div className="stepper">
              <button type="button" aria-label="하나 빼기" disabled={qty <= 1} onClick={() => setQty(qty - 1)}>−</button>
              <span aria-live="polite">{qty}</span>
              <button type="button" aria-label="하나 더하기" disabled={qty >= product.maxOrderQuantity} onClick={() => setQty(qty + 1)}>+</button>
            </div>
          </div>

          {product.soldOut && <p className="pd-soldout">모든 사이즈가 품절이에요</p>}
          <div className="pd-actions">
            <button type="button" className="pd-buy-now" disabled={product.soldOut || adding} onClick={() => addToCart('cart')}>구매하기</button>
            <button type="button" className="pd-add" disabled={product.soldOut || adding} onClick={() => addToCart()}>
              {adding ? '담는 중…' : '장바구니 담기'}
            </button>
          </div>
          {cartMsg && (
            <p className={cartMsg.ok ? 'cart-added' : 'field-error'}>
              {cartMsg.text}{cartMsg.ok && <> <Link to="/cart">장바구니 보기 ›</Link></>}
            </p>
          )}
          <ul className="pd-perks">
            <li>50,000원 이상 무료 배송</li>
            <li>구매 확정 전 교환·반품 신청</li>
            <li>한 번에 {product.maxOrderQuantity}개까지 주문</li>
          </ul>
          {!product.returnable && <p className="warn">교환·반품 제한: {product.returnLimitReason}</p>}
        </div>
      </div>

      <nav className="pd-tabs">
        <a href="#pd-info">상품 정보</a>
        {product.measurements.rows.length > 0 && <a href="#pd-size">사이즈</a>}
        {product.notices.length > 0 && <a href="#pd-notice">상품정보제공고시</a>}
        <a href="#pd-review">리뷰</a>
      </nav>

      <section id="pd-info" className="pd-section">
        <h2>DETAIL</h2>
        <div className="pd-detail">
          <div className="pd-detail-imgs">
            {images.slice(1, 4).map((img) => <img key={img.url} src={img.url} alt="" loading="lazy" />)}
          </div>
          {product.description && <p className="description">{product.description}</p>}
        </div>
      </section>

      {product.measurements.rows.length > 0 && (
        <section id="pd-size" className="pd-section">
          <h2>SIZE <small>(cm, 재는 방법에 따라 1~3cm 차이가 날 수 있어요)</small></h2>
          <div className="table-wrap">
            <table className="pd-table">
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
        <section id="pd-notice" className="pd-section">
          <h2>PRODUCT INFO</h2>
          <dl className="pd-notice">
            {product.notices.map((n) => <div key={n.name}><dt>{n.name}</dt><dd>{n.value}</dd></div>)}
          </dl>
        </section>
      )}

      <section id="pd-review" className="pd-section">
        <ProductReviews productCode={product.productCode} onSummary={onSummary} />
      </section>
    </article>
  )
}
