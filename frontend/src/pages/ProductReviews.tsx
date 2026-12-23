import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { SIZE_FEEL, fetchProductReviews, type ProductReviews as Data } from '../api/review'

const stars = (n: number) => '★★★★★'.slice(0, n) + '☆☆☆☆☆'.slice(0, 5 - n)

// 상품 상세의 리뷰: 평균 별점·사이즈 체감 분포·별점 분포 + 목록(사진만, 정렬, 페이지). 산 사람만 써요(구매 인증)
// onSummary: 리뷰 수·평균 별점을 상품 구조화 데이터(ProductJsonLd)에 넘겨요
export default function ProductReviews({ productCode, onSummary }: { productCode: string; onSummary?: (s: { count: number; average: number }) => void }) {
  const [sort, setSort] = useState('')
  const [photo, setPhoto] = useState(false)
  const [page, setPage] = useState(1)
  const [data, setData] = useState<Data | null>(null)
  const [zoom, setZoom] = useState<string | null>(null)

  useEffect(() => {
    let alive = true
    fetchProductReviews(productCode, { sort, photo, page }).then((d) => {
      if (!alive) return
      setData(d)
      if (!photo) onSummary?.({ count: d.count, average: d.average })   // 사진 리뷰만 보기는 수가 달라서 빼요
    }, () => {})
    return () => { alive = false }
  }, [productCode, sort, photo, page, onSummary])

  if (!data) return null
  const feelTotal = Object.values(data.sizeFeel).reduce((a, b) => a + b, 0)
  return (
    <section className="reviews" id="reviews">
      <h2>리뷰 {data.count > 0 && <small>{data.count}개</small>}</h2>
      <p className="review-policy-link"><Link to="/policy/reviews">리뷰 운영 정책</Link> · 모든 리뷰는 적립금(글 100P·사진 500P)을 받고 쓴 리뷰예요</p>
      {data.count === 0 ? <p className="hint">아직 리뷰가 없어요. 구매하신 분만 배송 완료 뒤 쓸 수 있어요.</p> : <>
        <div className="review-summary">
          <div className="review-avg"><strong>{data.average.toFixed(1)}</strong><span className="stars">{stars(Math.round(data.average))}</span></div>
          <div className="review-bars">
            {Object.entries(data.sizeFeel).map(([k, v]) => (
              <div key={k}><span>{SIZE_FEEL[k]}</span><i style={{ width: `${feelTotal ? (v / feelTotal) * 100 : 0}%` }} /><b>{feelTotal ? Math.round((v / feelTotal) * 100) : 0}%</b></div>
            ))}
          </div>
          <div className="review-bars">
            {Object.entries(data.stars).sort((a, b) => Number(b[0]) - Number(a[0])).map(([k, v]) => (
              <div key={k}><span>{k}점</span><i style={{ width: `${data.count ? (v / data.count) * 100 : 0}%` }} /><b>{v}</b></div>
            ))}
          </div>
        </div>
        <div className="review-tools">
          <label><input type="checkbox" checked={photo} onChange={(e) => { setPhoto(e.target.checked); setPage(1) }} /> 사진 리뷰만</label>
          <select value={sort} onChange={(e) => { setSort(e.target.value); setPage(1) }} aria-label="정렬">
            <option value="">최신순</option><option value="RATING_HIGH">별점 높은 순</option><option value="RATING_LOW">별점 낮은 순</option>
          </select>
        </div>
        <ul className="review-list">
          {data.items.map((r) => (
            <li key={r.reviewId}>
              <p className="review-head"><span className="stars">{stars(r.rating)}</span> <b>{r.writer}</b> · {r.createdAt.slice(0, 10)}{r.edited && ' (수정됨)'}</p>
              <p className="review-meta">{r.option} 구매 · 사이즈 <b>{SIZE_FEEL[r.sizeFeel]}</b></p>
              <p className="review-body">{r.content}</p>
              {r.images.length > 0 && <div className="review-images">{r.images.map((u) => <button type="button" key={u} onClick={() => setZoom(u)}><img src={u} alt="리뷰 사진" loading="lazy" /></button>)}</div>}
              {r.reply && <div className="review-reply"><b>판매자 답변</b> <small>{r.repliedAt?.slice(0, 10)}</small><p>{r.reply}</p></div>}
            </li>
          ))}
        </ul>
        {data.totalPages > 1 && (
          <div className="pager">
            <button type="button" disabled={page <= 1} onClick={() => setPage(page - 1)}>이전</button>
            <span>{page} / {data.totalPages}</span>
            <button type="button" disabled={page >= data.totalPages} onClick={() => setPage(page + 1)}>다음</button>
          </div>
        )}
      </>}
      <p className="hint small">리뷰 운영 기준: 구매 확인된 회원만 쓸 수 있어요. 욕설·비방, 광고, 개인정보 노출 리뷰만 숨기고, 숨긴 리뷰에 이의가 있으면 고객센터로 알려 주세요.</p>
      {zoom && <div className="review-zoom" role="dialog" onClick={() => setZoom(null)}><img src={zoom} alt="리뷰 사진 크게" /></div>}
    </section>
  )
}
