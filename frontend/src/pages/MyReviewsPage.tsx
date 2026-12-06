import { useCallback, useEffect, useState } from 'react'
import { Link, Navigate } from 'react-router'
import { ApiError } from '../api/auth'
import { useAuth } from '../auth/AuthContext'
import { SIZE_FEEL, deleteReview, fetchMyReviews, fetchWritable, writeReview, type MyReview, type Writable } from '../api/review'

const STARS = [5, 4, 3, 2, 1]

// 내 리뷰: 쓸 수 있는 상품(배송 완료) → 리뷰 쓰기(별점·사이즈 체감·10자 이상·사진 5장), 쓴 리뷰(적립 상태·답변·삭제)
export default function MyReviewsPage() {
  const { me } = useAuth()
  const [writable, setWritable] = useState<Writable[]>([])
  const [mine, setMine] = useState<MyReview[]>([])
  const [open, setOpen] = useState<string | null>(null)
  const [msg, setMsg] = useState<string | null>(null)
  const load = useCallback(() => {
    fetchWritable().then(setWritable, () => {})
    fetchMyReviews().then(setMine, () => {})
  }, [])
  useEffect(() => { if (me) load() }, [me, load])

  if (me === undefined) return <p className="empty">확인 중…</p>
  if (me === null) return <Navigate to="/login?next=/my/reviews" replace />

  return (
    <div className="my-reviews">
      <h1>내 리뷰</h1>
      <p className="hint">글 리뷰 100P · 사진 리뷰 500P를 구매 확정 때 적립해 드려요. <Link to="/my">내 정보로</Link></p>
      {msg && <p className="welcome">{msg}</p>}

      <h2>쓸 수 있는 리뷰 ({writable.length})</h2>
      {writable.length === 0 && <p className="hint">배송 완료된 상품이 있으면 여기에 나와요.</p>}
      <ul className="writable-list">
        {writable.map((w) => {
          const key = `${w.orderNo}:${w.productCode}`
          return (
            <li key={key}>
              <div className="writable-row">
                {w.imageUrl ? <img src={w.imageUrl} alt="" /> : <span className="thumb-empty" />}
                <div><b>{w.productName}</b><br /><small>{w.option} · 주문 {w.orderNo}</small></div>
                <button type="button" className="btn-sub" onClick={() => setOpen(open === key ? null : key)}>{open === key ? '닫기' : '리뷰 쓰기'}</button>
              </div>
              {open === key && <ReviewForm w={w} onDone={(earned) => { setOpen(null); setMsg(`리뷰를 올렸어요. ${earned}P는 구매 확정 때 적립돼요(이미 확정이면 바로).`); load() }} />}
            </li>
          )
        })}
      </ul>

      <h2>쓴 리뷰 ({mine.length})</h2>
      <ul className="review-list">
        {mine.map((r) => (
          <li key={r.reviewId}>
            <p className="review-head"><span className="stars">{'★'.repeat(r.rating)}{'☆'.repeat(5 - r.rating)}</span> <b>{r.productName}</b> · {r.createdAt.slice(0, 10)}
              {r.status === 'HIDDEN' && <span className="bad"> (숨김 처리됨)</span>}</p>
            <p className="review-meta">{r.option} · 사이즈 {SIZE_FEEL[r.sizeFeel]} · 적립 {r.point}P {r.pointStatus === 'PENDING' ? '(구매 확정 때)' : r.pointStatus === 'CONFIRMED' || r.pointStatus === 'USED_UP' ? '(적립됨)' : r.pointStatus === 'CLAWED_BACK' ? '(회수됨)' : ''}</p>
            <p className="review-body">{r.content}</p>
            {r.images.length > 0 && <div className="review-images">{r.images.map((u) => <img key={u} src={u} alt="" />)}</div>}
            {r.reply && <div className="review-reply"><b>판매자 답변</b><p>{r.reply}</p></div>}
            <button type="button" className="btn-link" onClick={() => {
              if (!confirm('리뷰를 지울까요? 받은 리뷰 적립금은 회수돼요.')) return
              deleteReview(r.reviewId).then(() => { setMsg('리뷰를 지웠어요'); load() }, (e) => setMsg(e instanceof ApiError ? e.problems.join(' / ') : '지우지 못했어요'))
            }}>삭제</button>
          </li>
        ))}
      </ul>
    </div>
  )
}

function ReviewForm({ w, onDone }: { w: Writable; onDone: (earned: number) => void }) {
  const [rating, setRating] = useState(5)
  const [sizeFeel, setSizeFeel] = useState('')
  const [content, setContent] = useState('')
  const [photos, setPhotos] = useState<File[]>([])
  const [err, setErr] = useState<string[] | null>(null)
  const [busy, setBusy] = useState(false)
  const submit = () => {
    setBusy(true)
    writeReview({ orderNo: w.orderNo, productCode: w.productCode, rating, sizeFeel, content }, photos)
      .then(() => onDone(photos.length > 0 ? 500 : 100), (e) => setErr(e instanceof ApiError ? e.problems : ['올리지 못했어요']))
      .finally(() => setBusy(false))
  }
  return (
    <div className="review-form">
      <div className="star-pick">{STARS.map((s) => <button type="button" key={s} className={rating >= s ? 'on' : ''} onClick={() => setRating(s)} aria-label={`${s}점`}>★</button>).reverse()}</div>
      <div className="feel-pick">
        {Object.entries(SIZE_FEEL).map(([k, v]) => <label key={k}><input type="radio" name="feel" checked={sizeFeel === k} onChange={() => setSizeFeel(k)} /> {v}</label>)}
      </div>
      <textarea value={content} onChange={(e) => setContent(e.target.value)} placeholder="착용감·두께·색감 등을 10자 이상 써 주세요" rows={4} maxLength={2000} />
      <small>{content.trim().length}자 / 최소 10자</small>
      <label className="file-pick">사진 (최대 5장, 1장 이상이면 사진 리뷰 500P)
        <input type="file" accept="image/jpeg,image/png,image/webp" multiple onChange={(e) => setPhotos(Array.from(e.target.files ?? []).slice(0, 5))} />
      </label>
      {err && <div className="form-error">{err.map((p) => <p key={p}>{p}</p>)}</div>}
      <button type="button" className="btn-dark" disabled={busy || !sizeFeel || content.trim().length < 10} onClick={submit}>리뷰 올리기</button>
    </div>
  )
}
