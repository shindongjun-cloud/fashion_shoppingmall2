import { useEffect, useState } from 'react'
import { can } from '../api/admin'
import { Link, useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import {
  PRODUCT_EDIT_ROLES, PRODUCT_STATUS_LABEL, fetchMasters, fetchProducts, type CategoryNode, type ProductPage,
} from '../api/adminProduct'
import { Pager } from './orderUi'
import { won } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const STATUSES = ['ALL', 'ON_SALE', 'DRAFT', 'PAUSED', 'ENDED'] as const
const SORTS = [
  { value: 'CREATED_DESC', label: '등록일 역순' },
  { value: 'NAME', label: '상품명순' },
  { value: 'SOLD_DESC', label: '30일 판매 많은 순' },
  { value: 'STOCK_ASC', label: '판매 가능 재고 적은 순' },
]

// 상품 목록 (카페24 "상품 목록" 참고): 상태별 건수, 검색(상품명·코드), 분류, 정렬. 줄을 누르면 상품 수정
export default function AdminProductsPage() {
  const { me } = useOutletContext<AdminCtx>()
  const [params, setParams] = useSearchParams()
  const q = {
    status: params.get('status') ?? 'ALL', keyword: params.get('keyword') ?? '', categoryId: params.get('categoryId') ?? '',
    sort: params.get('sort') ?? 'CREATED_DESC', page: Number(params.get('page') ?? '1') || 1, size: Number(params.get('size') ?? '20') || 20,
  }
  const [keyword, setKeyword] = useState(q.keyword)
  const [category, setCategory] = useState(q.categoryId)
  const [data, setData] = useState<ProductPage | null>(null)
  const [cats, setCats] = useState<CategoryNode[]>([])
  const [error, setError] = useState<string[] | null>(null)
  const key = params.toString()
  const canEdit = can(me, PRODUCT_EDIT_ROLES)

  useEffect(() => { fetchMasters().then((m) => setCats(m.categories), () => {}) }, [])
  useEffect(() => {
    let alive = true
    const p = new URLSearchParams(key)
    fetchProducts({
      status: p.get('status') ?? undefined, keyword: p.get('keyword') ?? undefined, categoryId: p.get('categoryId') ?? undefined,
      sort: p.get('sort') ?? undefined, page: Number(p.get('page') ?? '1') || 1, size: Number(p.get('size') ?? '20') || 20,
    }).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.problems : ['목록을 불러오지 못했어요']) } },
    )
    return () => { alive = false }
  }, [key])

  const set = (next: Record<string, string | number>) => {
    const p = new URLSearchParams(params)
    for (const [k, v] of Object.entries(next)) {
      if (v === '' || (k === 'status' && v === 'ALL') || (k === 'page' && v === 1)) p.delete(k); else p.set(k, String(v))
    }
    setParams(p)
  }
  const count = (s: string) => s === 'ALL' ? (data?.counts.reduce((a, c) => a + c.count, 0) ?? 0) : (data?.counts.find((c) => c.status === s)?.count ?? 0)

  return (
    <section>
      <div className="title-row">
        <h1 className="admin-title">상품 목록</h1>
        {canEdit && <Link to="/admin/products/new" className="btn-dark">상품 등록</Link>}
      </div>
      <div className="status-summary">
        {STATUSES.map((s) => (
          <button key={s} type="button" className={q.status === s ? 'on' : ''} onClick={() => set({ status: s, page: 1 })}>
            {s === 'ALL' ? '전체' : PRODUCT_STATUS_LABEL[s]} <b>{count(s)}</b>건
          </button>
        ))}
      </div>
      <form className="order-search" onSubmit={(e) => { e.preventDefault(); set({ keyword: keyword.trim(), categoryId: category, page: 1 }) }}>
        <div className="order-search-row">
          <label className="order-search-label">검색어</label>
          <div className="order-search-field"><input className="order-keyword" value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder="상품명 또는 상품 코드" /></div>
        </div>
        <div className="order-search-row">
          <label className="order-search-label">상품 분류</label>
          <div className="order-search-field"><select value={category} onChange={(e) => setCategory(e.target.value)}>
            <option value="">전체 분류</option>
            {cats.map((c) => <option key={c.id} value={c.id}>{'　'.repeat(c.depth)}{c.name}</option>)}
          </select></div>
        </div>
        <div className="order-search-actions">
          <button type="submit" className="btn-dark">검색</button>
          <button type="button" className="btn-sub" onClick={() => { setKeyword(''); setCategory(''); setParams(new URLSearchParams()) }}>초기화</button>
        </div>
      </form>
      <div className="list-tools">
        <select value={q.sort} onChange={(e) => set({ sort: e.target.value, page: 1 })} aria-label="정렬">
          {SORTS.map((s) => <option key={s.value} value={s.value}>{s.label}</option>)}
        </select>
        <select value={q.size} onChange={(e) => set({ size: Number(e.target.value), page: 1 })} aria-label="몇 개씩 보기">
          {[20, 50, 100].map((n) => <option key={n} value={n}>{n}개씩 보기</option>)}
        </select>
      </div>
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead>
            <tr>
              <th>이미지</th>
              <th>상품 코드</th>
              <th>상품명 / 분류</th>
              <th className="num">판매가</th>
              <th>상태</th>
              <th className="num">옵션</th>
              <th className="num">실재고 / 판매 가능</th>
              <th className="num">30일 판매</th>
              <th>판매 시작</th>
            </tr>
          </thead>
          <tbody>
            {data && data.items.length === 0 && <tr><td colSpan={9} className="admin-empty">검색된 상품이 없어요.</td></tr>}
            {data?.items.map((r) => (
              <tr key={r.productCode}>
                <td>{r.imageUrl ? <img src={r.imageUrl} alt="" className="product-thumb" /> : <span className="product-thumb empty" />}</td>
                <td className="mono"><Link to={`/admin/products/${encodeURIComponent(r.productCode)}`}>{r.productCode}</Link></td>
                <td><Link to={`/admin/products/${encodeURIComponent(r.productCode)}`}>{r.productName}</Link><br /><small className="admin-muted">{r.categoryPath}</small></td>
                <td className="num">{r.price === null ? <small className="admin-muted">미확정</small> : won(r.price)}
                  {r.draftPrice !== null && <><br /><small className="fault-seller">확정 대기 {won(r.draftPrice)}</small></>}</td>
                <td><span className={`ship-status prod-${r.status.toLowerCase()}`}>{PRODUCT_STATUS_LABEL[r.status]}</span></td>
                <td className="num">컬러 {r.colorCount} · SKU {r.skuCount}{r.soldOutSkus > 0 && <><br /><small className="fault-seller">품절 {r.soldOutSkus}</small></>}</td>
                <td className="num">{r.stock} / <b>{r.available}</b></td>
                <td className="num">{r.sold30d}</td>
                <td>{r.saleStartAt ? r.saleStartAt.slice(0, 10) : '-'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => set({ page: p })} />}
    </section>
  )
}
