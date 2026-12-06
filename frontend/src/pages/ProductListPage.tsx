import { useEffect, useState } from 'react'
import { Link, useOutletContext, useParams, useSearchParams } from 'react-router'
import { fetchProducts, formatPrice, type CategoryNode, type Page, type ProductCard, type Sort } from '../api/product'

const SORTS: { value: Sort; label: string }[] = [
  { value: 'new', label: '신상품순' },
  { value: 'priceAsc', label: '낮은 가격순' },
  { value: 'priceDesc', label: '높은 가격순' },
]

// 상품 목록: /  (전체) · /category/OUTER (대분류) · /category/OUTER-CT (소분류). 정렬·페이지는 주소 뒤 ?sort=&page=
export default function ProductListPage() {
  const { code } = useParams()
  const categories = useOutletContext<CategoryNode[]>()
  const [params, setParams] = useSearchParams()
  const sort = (SORTS.some((s) => s.value === params.get('sort')) ? params.get('sort') : 'new') as Sort
  const page = Math.max(1, Number(params.get('page')) || 1)
  const keyword = (params.get('q') ?? '').trim()

  const [data, setData] = useState<Page<ProductCard> | null>(null)
  const [error, setError] = useState<string | null>(null)
  const key = `${code}|${keyword}|${sort}|${page}`
  const [loadedKey, setLoadedKey] = useState<string | null>(null)

  useEffect(() => {
    const ctrl = new AbortController()   // 빠르게 바꿀 때 늦게 온 옛 응답이 덮어쓰지 않게
    fetchProducts({ category: code, q: keyword || undefined, sort, page }, ctrl.signal)
      .then((d) => { setData(d); setError(null); setLoadedKey(key) })
      .catch((e: Error) => { if (!ctrl.signal.aborted) { setError(e.message); setLoadedKey(key) } })
    return () => ctrl.abort()
  }, [code, keyword, sort, page, key])

  // 화면 제목: 소분류면 "Outer > 코트", 대분류면 "Outer"
  const top = categories.find((t) => t.code === code || t.children.some((c) => c.code === code))
  const leaf = top?.children.find((c) => c.code === code)
  const loading = loadedKey !== key

  const go = (next: { sort?: Sort; page?: number }) => {
    const q = new URLSearchParams(params)
    if (next.sort) { q.set('sort', next.sort); q.delete('page') }
    if (next.page) q.set('page', String(next.page))
    setParams(q)
    window.scrollTo(0, 0)
  }

  return (
    <>
      <div className="list-head">
        <h1>
          {keyword ? <>‘{keyword}’ 검색 결과</> : !code ? '전체 상품' : top ? (
            <>{leaf ? <><Link to={`/category/${top.code}`}>{top.name}</Link> <span className="crumb">›</span> {leaf.name}</> : top.name}</>
          ) : code}
          {data && !loading && <span className="count">{data.total.toLocaleString('ko-KR')}개</span>}
        </h1>
        <div className="sorts" role="group" aria-label="정렬">
          {SORTS.map((s) => (
            <button key={s.value} type="button" className={s.value === sort ? 'on' : ''} onClick={() => go({ sort: s.value })}>
              {s.label}
            </button>
          ))}
        </div>
      </div>
      {top && (
        <div className="chips">
          <Link to={`/category/${top.code}`} className={!leaf ? 'on' : ''}>전체</Link>
          {top.children.map((c) => (
            <Link key={c.code} to={`/category/${c.code}`} className={c.code === code ? 'on' : ''}>{c.name}</Link>
          ))}
        </div>
      )}

      {error && <p className="error">상품을 못 불러왔어요: {error} (백엔드가 켜져 있나요?)</p>}
      {data && data.items.length === 0 && !loading && (
        data.total > 0
          ? <div className="empty">이 페이지에는 상품이 없어요 (전체 {data.totalPages}페이지)<br />
              <button type="button" className="link" onClick={() => go({ page: 1 })}>첫 페이지로</button></div>
          : <p className="empty">판매 중인 상품이 없어요</p>
      )}

      <ul className={`grid${loading ? ' loading' : ''}`}>
        {data?.items.map((p) => (
          <li key={p.productCode} className={p.soldOut ? 'sold-out' : ''}>
            <Link to={`/products/${p.productCode}`}>
              <div className="thumb">
                {p.imageUrl && <img src={p.imageUrl} alt={p.imageAlt ?? p.productName} loading="lazy" />}
                {p.soldOut && <span className="badge">품절</span>}
              </div>
              <div className="card-cat">{p.categoryName}</div>
              <div className="card-name">{p.productName}</div>
              <div className="card-price">{formatPrice(p.price)}</div>
              <div className="swatches">
                {p.colors.map((c) => <span key={c.code} title={c.name} style={{ background: c.hex }} />)}
              </div>
            </Link>
          </li>
        ))}
      </ul>

      {data && data.totalPages > 1 && <Pager page={data.page} totalPages={data.totalPages} onGo={(n) => go({ page: n })} />}
    </>
  )
}

// 페이지 번호: 현재 앞뒤 2개씩 + 처음·끝
function Pager({ page, totalPages, onGo }: { page: number; totalPages: number; onGo: (n: number) => void }) {
  const nums: number[] = []
  for (let n = Math.max(1, page - 2); n <= Math.min(totalPages, page + 2); n++) nums.push(n)
  return (
    <nav className="pager" aria-label="페이지">
      <button type="button" disabled={page <= 1} onClick={() => onGo(page - 1)}>‹ 이전</button>
      {nums[0] > 1 && <><button type="button" onClick={() => onGo(1)}>1</button>{nums[0] > 2 && <span>…</span>}</>}
      {nums.map((n) => (
        <button key={n} type="button" className={n === page ? 'on' : ''} aria-current={n === page ? 'page' : undefined} onClick={() => onGo(n)}>{n}</button>
      ))}
      {nums[nums.length - 1] < totalPages && <>{nums[nums.length - 1] < totalPages - 1 && <span>…</span>}<button type="button" onClick={() => onGo(totalPages)}>{totalPages}</button></>}
      <button type="button" disabled={page >= totalPages} onClick={() => onGo(page + 1)}>다음 ›</button>
    </nav>
  )
}
