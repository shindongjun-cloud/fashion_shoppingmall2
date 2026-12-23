import { useCallback, useEffect, useState } from 'react'
import { can } from '../api/admin'
import { Link, useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import {
  PRIVATE_REASON_LABEL, REVIEW_ADMIN_ROLES, REVIEW_STATUS_LABEL, SIZE_FEEL, fetchAdminReviews, hideReview, replyReview, unhideReview,
  type AdminReview, type AdminReviewPage,
} from '../api/review'
import { Pager } from './orderUi'
import { shortDt } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const TABS = [
  { value: 'ALL', label: '전체' }, { value: 'POSTED', label: '게시' }, { value: 'UNANSWERED', label: '답변 대기' },
  { value: 'HIDDEN', label: '숨김' }, { value: 'DELETED', label: '삭제' },
]

// 리뷰 관리 (카페24 "게시물 관리 > 상품 리뷰" 참고): 상태 탭·별점·사진·검색, 답변, 숨김(공개한 기준 3가지)·숨김 해제
// 리뷰 적립금 상태 (POINT_EARNING_STATUS)
const POINT_STATUS: Record<string, string> = { PENDING: '적립 예정', CONFIRMED: '적립 확정', CANCELED: '적립 취소' }

export default function AdminReviewsPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = can(me, REVIEW_ADMIN_ROLES)
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') ?? 'ALL'
  const [keyword, setKeyword] = useState(params.get('keyword') ?? '')
  const [data, setData] = useState<AdminReviewPage | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const key = params.toString()

  const load = useCallback(() => {
    const p = new URLSearchParams(key)
    const t = p.get('tab') ?? 'ALL'
    fetchAdminReviews({
      status: t === 'UNANSWERED' ? 'POSTED' : t, unanswered: t === 'UNANSWERED', rating: p.get('rating') ?? undefined,
      photo: p.get('photo') === '1', keyword: p.get('keyword') ?? undefined, page: Number(p.get('page') ?? '1') || 1,
    }).then(setData, (e) => setMsg({ ok: false, text: e instanceof ApiError ? e.problems.join(' / ') : '불러오지 못했어요' }))
  }, [key])
  useEffect(load, [load])
  const set = (next: Record<string, string | number>) => {
    const p = new URLSearchParams(params)
    for (const [k, v] of Object.entries(next)) if (v === '' || (k === 'page' && v === 1) || (k === 'tab' && v === 'ALL')) p.delete(k); else p.set(k, String(v))
    setParams(p)
  }
  const act = (p: Promise<void>, ok: string) => p.then(() => { setMsg({ ok: true, text: ok }); load() }, (e) => setMsg({ ok: false, text: e instanceof ApiError ? e.problems.join(' / ') : '실패했어요' }))
  const count = (t: string) => t === 'ALL' ? Object.entries(data?.counts ?? {}).filter(([k]) => k !== 'UNANSWERED').reduce((a, [, v]) => a + v, 0) : (data?.counts[t] ?? 0)

  return (
    <section>
      <h1 className="admin-title">리뷰 관리</h1>
      <div className="order-tabs" role="tablist">
        {TABS.map((t) => <button key={t.value} type="button" className={tab === t.value ? 'on' : ''} onClick={() => set({ tab: t.value, page: 1 })}>{t.label}<b>{count(t.value)}</b></button>)}
      </div>
      <div className="inventory-bar">
        <form className="scan-form" onSubmit={(e) => { e.preventDefault(); set({ keyword: keyword.trim(), page: 1 }) }}>
          <input value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder="상품명·상품 코드·주문번호" />
          <button type="submit" className="btn-dark">검색</button>
        </form>
        <select value={params.get('rating') ?? ''} onChange={(e) => set({ rating: e.target.value, page: 1 })} aria-label="별점">
          <option value="">모든 별점</option>{[5, 4, 3, 2, 1].map((r) => <option key={r} value={r}>{r}점</option>)}
        </select>
        <label className="list-tools"><input type="checkbox" checked={params.get('photo') === '1'} onChange={(e) => set({ photo: e.target.checked ? '1' : '', page: 1 })} /> 사진 리뷰만</label>
      </div>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      <div className="admin-review-list">
        {data && data.items.length === 0 && <p className="admin-empty">리뷰가 없어요.</p>}
        {data?.items.map((r) => <ReviewCard key={r.reviewId} r={r} canEdit={canEdit} act={act} />)}
      </div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => set({ page: p })} />}
      <p className="admin-muted">숨김은 공개한 기준(욕설·비방, 광고, 개인정보 노출) 안에서만 해요. 불리한 리뷰를 골라 숨기면 안 돼요(전자상거래법, 검증 필요). 욕설·광고 숨김은 확정된 리뷰 적립금을 회수하고, 숨김을 풀어도 다시 주지 않아요.</p>
    </section>
  )
}

function ReviewCard({ r, canEdit, act }: { r: AdminReview; canEdit: boolean; act: (p: Promise<void>, ok: string) => void }) {
  const [reply, setReply] = useState(r.reply ?? '')
  const [editing, setEditing] = useState(false)
  const [hideReason, setHideReason] = useState('')
  return (
    <article className={`admin-review status-${r.status.toLowerCase()}`}>
      <header>
        <span className="stars">{'★'.repeat(r.rating)}{'☆'.repeat(5 - r.rating)}</span>
        <Link to={`/admin/products/${encodeURIComponent(r.productCode)}`}>{r.productName}</Link>
        <small className="admin-muted">{r.option} · 사이즈 {SIZE_FEEL[r.sizeFeel]} · {r.memberName ?? '-'} #{r.memberId} · 주문 <span className="mono">{r.orderNo}</span> · {shortDt(r.createdAt)}{r.edited && ' (수정됨)'}</small>
        <span className={`ship-status review-${r.status.toLowerCase()}`}>{REVIEW_STATUS_LABEL[r.status]}{r.privateReason && ` · ${PRIVATE_REASON_LABEL[r.privateReason]}`}</span>
        <small className="admin-muted">적립 {r.point}P {POINT_STATUS[r.pointStatus ?? ''] ?? ''}</small>
      </header>
      {r.content && <p>{r.content}</p>}
      {r.images.length > 0 && <div className="review-images">{r.images.map((u) => <a key={u} href={u} target="_blank" rel="noreferrer"><img src={u} alt="" /></a>)}</div>}
      {r.reply && !editing && <div className="review-reply"><b>답변</b> <small>{r.replyBy} · {r.repliedAt && shortDt(r.repliedAt)}</small><p>{r.reply}</p></div>}
      {canEdit && r.status !== 'DELETED' && (
        <footer>
          {editing ? <>
            <textarea value={reply} onChange={(e) => setReply(e.target.value)} rows={3} placeholder="답변 (비우고 저장하면 답변 삭제)" />
            <button type="button" className="btn-dark small" onClick={() => { act(replyReview(r.reviewId, reply), reply.trim() ? '답변을 저장했어요' : '답변을 지웠어요'); setEditing(false) }}>저장</button>
            <button type="button" className="btn-sub small" onClick={() => setEditing(false)}>취소</button>
          </> : <button type="button" className="btn-sub small" onClick={() => setEditing(true)}>{r.reply ? '답변 고치기' : '답변 쓰기'}</button>}
          {r.status === 'POSTED' && <>
            <select value={hideReason} onChange={(e) => setHideReason(e.target.value)} aria-label="숨김 사유">
              <option value="">숨김 사유</option><option value="ABUSE">욕설·비방</option><option value="AD">광고</option><option value="PRIVACY">개인정보 노출</option>
            </select>
            <button type="button" className="btn-link" disabled={!hideReason} onClick={() => act(hideReview(r.reviewId, hideReason), '숨겼어요')}>숨김</button>
          </>}
          {r.status === 'HIDDEN' && r.privateReason !== 'RETURNED' && <button type="button" className="btn-link" onClick={() => act(unhideReview(r.reviewId), '다시 게시했어요')}>숨김 해제</button>}
        </footer>
      )}
    </article>
  )
}
