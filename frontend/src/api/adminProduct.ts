// 관리자 상품 관리 API (backend/.../product/admin/AdminProductController.java)
import { postJson } from './auth'
import { getJson } from './admin'

export type ProductStatus = 'DRAFT' | 'ON_SALE' | 'PAUSED' | 'ENDED'
export const PRODUCT_STATUS_LABEL: Record<string, string> = { DRAFT: '작성 중', ON_SALE: '판매 중', PAUSED: '일시 중지', ENDED: '판매 종료' }
export const SALE_STATUS_LABEL: Record<string, string> = { ON_SALE: '판매 중', PAUSED: '일시 중지', ENDED: '단종' }
/** 상품을 고칠 수 있는 역할 (서버 AdminProductService.EDIT_ROLES) */
export const PRODUCT_EDIT_ROLES = ['SUPER', 'PRODUCT_MD']
export const PRODUCT_VIEW_ROLES = ['SUPER', 'PRODUCT_MD', 'CS', 'WAREHOUSE', 'MARKETING']

export type ProductRow = {
  productCode: string
  productName: string
  categoryPath: string
  status: ProductStatus
  price: number | null
  draftPrice: number | null
  imageUrl: string | null
  colorCount: number
  skuCount: number
  soldOutSkus: number
  stock: number
  available: number
  sold30d: number
  saleStartAt: string | null
  createdAt: string
}

export type ProductPage = {
  items: ProductRow[]; page: number; pageSize: number; total: number; totalPages: number
  counts: { status: ProductStatus; count: number }[]
}

export type CategoryNode = { id: number; parentId: number | null; code: string; name: string; depth: number; displayOrder: number; leaf: boolean; productCount: number }
export type Option = { id: number; code: string; name: string; extra: string | null }
export type Masters = { categories: CategoryNode[]; colors: Option[]; sizeGroups: Option[]; noticeCategories: Option[]; measurementItems: Option[] }

export type SkuRow = { skuId: number; skuCode: string; sizeName: string; status: string; stock: number; reserved: number; available: number }
export type ColorRow = { productColorId: number; colorId: number; colorName: string; colorHex: string; displayOrder: number; status: string; skus: SkuRow[] }

export type ProductDetail = {
  productCode: string
  productName: string
  categoryId: number
  categoryPath: string
  seasonYear: number | null
  seasonTerm: string | null
  sizeGroupId: number
  sizeGroupName: string
  sizes: { sizeId: number; code: string; name: string }[]
  noticeCategory: string
  description: string | null
  maxOrderQuantity: number
  returnLimitReason: string | null
  status: ProductStatus
  saleStartAt: string | null
  colors: ColorRow[]
  media: { seq: number; productColorId: number | null; url: string; alt: string; displayOrder: number }[]
  measurements: { itemCode: string; itemName: string; sizeId: number; sizeName: string; value: number }[]
  notices: { lawItemNo: number; name: string; required: boolean; value: string | null }[]
  prices: { startAt: string; listPrice: number; reason: string | null; status: string; createdBy: string | null; confirmedBy: string | null; current: boolean }[]
  gateProblems: string[]
  canEdit: boolean
}

export type ProductForm = {
  productCode?: string
  productName: string
  categoryId: number | null
  seasonYear: number | null
  seasonTerm: string | null
  sizeGroupId?: number | null
  noticeCategory?: string
  description: string
  maxOrderQuantity: number
  returnLimitReason: string
}

export type ProductQuery = { status?: string; keyword?: string; categoryId?: string; sort?: string; page?: number; size?: number }

const enc = encodeURIComponent
function qs(q: Record<string, string | number | undefined>) {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) if (v !== undefined && v !== '') p.set(k, String(v))
  return p.toString()
}
const base = (code: string) => `/api/admin/products/${enc(code)}`

export const fetchProducts = (q: ProductQuery) => getJson<ProductPage>(`/api/admin/products?${qs(q)}`)
export const fetchMasters = () => getJson<Masters>('/api/admin/products/masters')
export const fetchProduct = (code: string) => getJson<ProductDetail>(base(code))
export const createProduct = (f: ProductForm) => postJson<{ productCode: string }>('/api/admin/products', f)
export const updateProduct = (code: string, f: ProductForm) => postJson<void>(base(code), f)
export const addColor = (code: string, colorId: number) => postJson<void>(`${base(code)}/colors`, { colorId })
export const setColorStatus = (code: string, pcId: number, status: string) => postJson<void>(`${base(code)}/colors/${pcId}/status`, { status })
export const setSkuStatus = (code: string, skuId: number, status: string) => postJson<void>(`${base(code)}/skus/${skuId}/status`, { status })
export const addMedia = (code: string, productColorId: number | null, url: string, alt: string) =>
  postJson<void>(`${base(code)}/media`, { productColorId, url, alt })
export const removeMedia = (code: string, seq: number) => postJson<void>(`${base(code)}/media/${seq}/delete`, {})
export const saveMeasurements = (code: string, values: Record<string, Record<number, number | null>>) =>
  postJson<void>(`${base(code)}/measurements`, values)
export const saveNotices = (code: string, values: Record<number, string>) => postJson<void>(`${base(code)}/notices`, values)
export const draftPrice = (code: string, listPrice: number, startAt: string | null, reason: string) =>
  postJson<void>(`${base(code)}/prices`, { listPrice, startAt, reason })
export const confirmPrice = (code: string) => postJson<void>(`${base(code)}/prices/confirm`, {})
export const cancelPrice = (code: string) => postJson<void>(`${base(code)}/prices/cancel`, {})
export const setSale = (code: string, action: 'OPEN' | 'PAUSE' | 'END') => postJson<void>(`${base(code)}/sale`, { action })
export const createCategory = (parentId: number | null, code: string, name: string, displayOrder: number) =>
  postJson<{ id: number }>('/api/admin/categories', { parentId, code, name, displayOrder })
export const renameCategory = (id: number, name: string, displayOrder: number) =>
  postJson<void>(`/api/admin/categories/${id}`, { name, displayOrder })
export const createColor = (code: string, name: string, hex: string) => postJson<{ id: number }>('/api/admin/colors', { code, name, hex })
export const createSizeGroup = (name: string, sizes: string[]) => postJson<{ id: number }>('/api/admin/size-groups', { name, sizes })
