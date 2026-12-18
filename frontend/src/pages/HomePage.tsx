import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { fetchProducts, type ProductCard } from '../api/product'
import ProductTile from '../components/ProductTile'

// 첫 화면: 큰 화보(3장, 6초마다 넘어가요) → 컬렉션(카테고리 4개) → 새로 들어온 상품 → 브랜드 이야기
const SLIDES = [
  { img: '/images/brand/hero-meadow.webp', eyebrow: 'SEASONAL EDIT', title: ['AUTUMN', 'COLLECTION'], text: 'Timeless pieces for everyday life,\nselected by Slow Archive.', to: '/shop' },
  { img: '/images/brand/hero-living.webp', eyebrow: 'KNIT EDIT', title: ['QUIET', 'WARMTH'], text: 'Soft knits in cashmere and wool,\nmade for slower days.', to: '/category/KNIT' },
  { img: '/images/brand/hero-cafe.webp', eyebrow: 'SHIRT EDIT', title: ['EVERYDAY', 'SHIRTS'], text: 'Worn alone or layered,\nthe shirts you keep reaching for.', to: '/category/SHIRT' },
]
const COLLECTION = [
  { code: 'OUTER', label: 'OUTER', ko: '아우터' },
  { code: 'KNIT', label: 'KNIT', ko: '니트' },
  { code: 'BOTTOM', label: 'BOTTOM', ko: '팬츠' },
  { code: 'SHIRT', label: 'SHIRT', ko: '셔츠' },
]

function Hero() {
  const [i, setI] = useState(0)
  const [paused, setPaused] = useState(false)
  useEffect(() => {
    if (paused) return
    const t = setTimeout(() => setI((n) => (n + 1) % SLIDES.length), 6000)
    return () => clearTimeout(t)
  }, [i, paused])
  const go = (n: number) => setI((n + SLIDES.length) % SLIDES.length)
  return (
    <section className="hero" aria-roledescription="carousel" onMouseEnter={() => setPaused(true)} onMouseLeave={() => setPaused(false)}>
      {SLIDES.map((s, n) => (
        <div key={s.img} className={`hero-slide${n === i ? ' on' : ''}`} aria-hidden={n !== i}>
          <img src={s.img} alt="" />
          <div className="hero-copy">
            <p className="hero-eyebrow">{s.eyebrow}</p>
            <h1>{s.title.map((t) => <span key={t}>{t}</span>)}</h1>
            <p className="hero-text">{s.text}</p>
            <Link to={s.to} className="hero-btn" tabIndex={n === i ? 0 : -1}>SHOP NOW <span aria-hidden="true">→</span></Link>
          </div>
        </div>
      ))}
      <button type="button" className="hero-arrow prev" aria-label="이전 화보" onClick={() => go(i - 1)}>‹</button>
      <button type="button" className="hero-arrow next" aria-label="다음 화보" onClick={() => go(i + 1)}>›</button>
      <div className="hero-dots">
        {SLIDES.map((s, n) => <button key={s.img} type="button" className={n === i ? 'on' : ''} aria-label={`${n + 1}번째 화보`} onClick={() => go(n)} />)}
      </div>
    </section>
  )
}

export default function HomePage() {
  const [covers, setCovers] = useState<Record<string, ProductCard | undefined>>({})
  const [news, setNews] = useState<ProductCard[] | null>(null)
  useEffect(() => {
    document.title = 'SLOW ARCHIVE — Clothing for everyday life'
    const ctrl = new AbortController()
    fetchProducts({ sort: 'new', page: 1 }, ctrl.signal).then((d) => setNews(d.items.slice(0, 8)), () => setNews([]))
    COLLECTION.forEach((c) =>
      fetchProducts({ category: c.code, sort: 'priceDesc', page: 1 }, ctrl.signal)
        .then((d) => setCovers((m) => ({ ...m, [c.code]: d.items[0] })), () => {}))
    return () => ctrl.abort()
  }, [])

  return (
    <>
      <Hero />

      <section className="home-section">
        <div className="home-head">
          <h2>COLLECTION</h2>
          <Link to="/shop" className="home-more">VIEW ALL <span aria-hidden="true">→</span></Link>
        </div>
        <ul className="collection">
          {COLLECTION.map((c) => (
            <li key={c.code}>
              <Link to={`/category/${c.code}`}>
                <div className="collection-img">{covers[c.code]?.imageUrl && <img src={covers[c.code]!.imageUrl!} alt="" loading="lazy" />}</div>
                <p><b>{c.label}</b><span>{c.ko}</span></p>
              </Link>
            </li>
          ))}
        </ul>
      </section>

      <section className="home-section">
        <div className="home-head">
          <h2>NEW ARRIVALS</h2>
          <Link to="/shop" className="home-more">SHOP ALL <span aria-hidden="true">→</span></Link>
        </div>
        <ul className="tiles">{news?.map((p) => <ProductTile key={p.productCode} p={p} />)}</ul>
      </section>

      <section className="story">
        <img src="/images/brand/wardrobe.webp" alt="" loading="lazy" />
        <div className="story-copy">
          <p className="hero-eyebrow">OUR STORY</p>
          <h2>CLOTHING FOR<br />EVERYDAY LIFE</h2>
          <p>유행보다 오래 입는 옷을 고릅니다.<br />좋은 소재, 담백한 실루엣, 그리고 천천히 쌓이는 옷장.</p>
          <Link to="/shop" className="hero-btn dark">DISCOVER <span aria-hidden="true">→</span></Link>
        </div>
      </section>
    </>
  )
}
