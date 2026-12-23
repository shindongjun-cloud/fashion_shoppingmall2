// 리뷰 API (backend/.../review/ReviewController.java)
import { ApiError, csrfHeader, postJson } from './auth'
import { getJson } from './admin'

export const SIZE_FEEL: Record<string, string> = { SMALL: '작아요', TRUE_TO_SIZE: '정사이즈예요', LARGE: '커요' }
export type PublicReview = {
  reviewId: number; writer: string; rating: number; sizeFeel: string; option: string; content: string; images: string[]
  createdAt: string; edited: boolean; reply: string | null; repliedAt: string | null
}
export type ProductReviews = {
  count: number; average: number; sizeFeel: Record<string, number>; stars: Record<string, number>; items: PublicReview[]; page: number; totalPages: number
}
export type Writable = { orderNo: string; productCode: string; productName: string; option: string; imageUrl: string | null; deliveredAt: string | null }
export type MyReview = {
  reviewId: number; orderNo: string; productCode: string; productName: string; option: string; rating: number; sizeFeel: string
  content: string; images: string[]; status: string; createdAt: string; edited: boolean; reply: string | null; point: number; pointStatus: string | null
}
export type AdminReview = {
  reviewId: number; productCode: string; productName: string; option: string; memberId: number; memberName: string | null; orderNo: string
  rating: number; sizeFeel: string; content: string | null; images: string[]; status: string; privateReason: string | null
  createdAt: string; edited: boolean; reply: string | null; replyBy: string | null; repliedAt: string | null; point: number; pointStatus: string | null
}
export type AdminReviewPage = { items: AdminReview[]; page: number; totalPages: number; total: number; counts: Record<string, number> }
export const REVIEW_STATUS_LABEL: Record<string, string> = { POSTED: '게시', HIDDEN: '숨김', DELETED: '삭제' }
export const PRIVATE_REASON_LABEL: Record<string, string> = {
  ABUSE: '욕설·비방', AD: '광고', PRIVACY: '개인정보 노출', RETURNED: '반품 완료(자동)', AUTHOR_DELETE: '작성자 삭제', WITHDRAW: '탈퇴',
}
export const REVIEW_ADMIN_ROLES = 'review.manage'   // 권한 코드 (DB 역할 권한)

export async function fetchProductReviews(code: string, q: { sort?: string; photo?: boolean; page?: number }) {
  const p = new URLSearchParams()
  if (q.sort) p.set('sort', q.sort)
  if (q.photo) p.set('photo', 'true')
  if (q.page && q.page > 1) p.set('page', String(q.page))
  const res = await fetch(`/api/products/${encodeURIComponent(code)}/reviews?${p}`)
  if (!res.ok) throw new ApiError([`서버 응답 ${res.status}`])
  return (await res.json()) as ProductReviews
}
export const fetchWritable = () => getJson<Writable[]>('/api/me/reviews/writable')
export const fetchMyReviews = () => getJson<MyReview[]>('/api/me/reviews')
export const deleteReview = (id: number) => postJson<void>(`/api/me/reviews/${id}/delete`, {})

async function multipart(url: string, body: unknown, photos: File[]) {
  const form = new FormData()
  form.set('form', JSON.stringify(body))
  for (const p of photos) form.append('photos', p)
  const res = await fetch(url, { method: 'POST', headers: await csrfHeader(), body: form })
  const data = await res.json().catch(() => null)
  if (!res.ok) throw new ApiError(data?.problems ?? [res.status === 413 ? '사진이 너무 커요(10MB까지)' : `서버 응답 ${res.status}`])
  return data
}
export const writeReview = (f: { orderNo: string; productCode: string; rating: number; sizeFeel: string; content: string }, photos: File[]) =>
  multipart('/api/me/reviews', f, photos) as Promise<{ reviewId: number }>
export const editReview = (id: number, f: { rating: number; sizeFeel: string; content: string; removeSeqs: number[] }, photos: File[]) =>
  multipart(`/api/me/reviews/${id}`, f, photos)

export function fetchAdminReviews(q: { status?: string; rating?: string; photo?: boolean; unanswered?: boolean; keyword?: string; page?: number }) {
  const p = new URLSearchParams()
  for (const [k, v] of Object.entries(q)) if (v !== undefined && v !== '' && v !== false) p.set(k, String(v))
  return getJson<AdminReviewPage>(`/api/admin/reviews?${p}`)
}
export const hideReview = (id: number, reason: string) => postJson<void>(`/api/admin/reviews/${id}/hide`, { reason })
export const unhideReview = (id: number) => postJson<void>(`/api/admin/reviews/${id}/unhide`, {})
export const replyReview = (id: number, content: string) => postJson<void>(`/api/admin/reviews/${id}/reply`, { content })
