// 백엔드 상품 조회 API (backend/.../product/catalog/ProductController.java)
export type CategoryNode = { code: string; name: string; children: CategoryNode[] }
export type ColorChip = { code: string; name: string; hex: string }
/** 지금 적용되는 할인 행사 (없으면 null). rate = 정가 대비 할인율(%) */
export type Promo = { name: string; text: string | null; rate: number; endAt: string }

export type ProductCard = {
  productCode: string
  productName: string
  categoryCode: string
  categoryName: string
  price: number
  imageUrl: string | null
  hoverImageUrl?: string | null   // 두 번째 사진 (마우스를 올리면)
  imageAlt: string | null
  colors: ColorChip[]
  soldOut: boolean
  saleStartAt: string
  listPrice: number          // 정가. price(판매가)와 다르면 할인 중
  promotion: Promo | null
}

export type Page<T> = { items: T[]; page: number; pageSize: number; total: number; totalPages: number }

export type SizeOption = { sizeCode: string; sizeName: string; skuCode: string; soldOut: boolean }
export type Credit = { photographer: string; photographerUrl: string | null; pageUrl: string | null; source: string }
export type Image = { url: string; alt: string | null; credit: Credit | null }
export type ColorOption = ColorChip & { images: Image[]; sizes: SizeOption[] }

export type ProductDetail = {
  productCode: string
  productName: string
  categoryCode: string
  categoryName: string
  parentCategoryCode: string | null
  parentCategoryName: string | null
  price: number
  description: string | null
  seasonYear: number | null
  seasonName: string | null
  maxOrderQuantity: number
  returnable: boolean
  returnLimitReason: string | null
  colors: ColorOption[]
  measurements: { sizes: string[]; rows: { item: string; values: (number | null)[] }[] }
  notices: { name: string; value: string }[]
  soldOut: boolean
  listPrice: number
  promotion: Promo | null
}

export type Sort = 'new' | 'priceAsc' | 'priceDesc'

export class NotFoundError extends Error {}

async function getJson<T>(url: string, signal?: AbortSignal): Promise<T> {
  const res = await fetch(url, { signal })
  if (res.status === 404) throw new NotFoundError('없는 상품이에요')
  if (!res.ok) throw new Error(`서버 응답 ${res.status}`)
  return res.json() as Promise<T>
}

export const fetchCategories = (signal?: AbortSignal) => getJson<CategoryNode[]>('/api/categories', signal)

export function fetchProducts(params: { category?: string; q?: string; sort: Sort; page: number }, signal?: AbortSignal) {
  const q = new URLSearchParams({ sort: params.sort, page: String(params.page) })
  if (params.category) q.set('category', params.category)
  if (params.q) q.set('q', params.q)
  return getJson<Page<ProductCard>>(`/api/products?${q}`, signal)
}

export const fetchProduct = (code: string, signal?: AbortSignal) =>
  getJson<ProductDetail>(`/api/products/${encodeURIComponent(code)}`, signal)

export const formatPrice = (n: number) => `${n.toLocaleString('ko-KR')}원`
