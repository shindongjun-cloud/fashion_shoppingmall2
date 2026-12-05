import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { ApiError } from '../api/auth'
import type { Page } from '../api/admin'
import { fetchClaims, type ClaimRow } from '../api/adminOrder'
import { REFUND_STATUS_LABEL } from '../api/order'
import { Pager, SearchPanel } from './orderUi'
import { shortDt, useOrderQuery, won, type KeywordOption } from './orderQuery'

// 공통 코드(CLAIM_TYPE·CLAIM_STATUS·CLAIM_REQUESTER_TYPE) 관리자 이름 그대로
const TYPE: Record<string, string> = {
  PAID_CANCEL: '결제 후 취소', SOLD_OUT: '품절 취소', RETURN_EXCHANGE: '반품·교환', BOUNCE_REFUND: '반송 뒤 환불',
  DELIVERY_ACCIDENT: '배송 사고 환불', UNREQUESTED_RETURN: '신청 없는 반품',
}
const STATUS: Record<string, string> = {
  RECEIVED: '접수', PROCESSING: '처리 중', COLLECTING: '회수 중', INSPECTING: '검수 중', COMPLETED: '완료', WITHDRAWN: '철회',
}
const REQUESTER: Record<string, string> = { ORDERER: '주문자', ADMIN_PROXY: '관리자 대리', SYSTEM: '시스템' }
/** 2026-12-05T22:37:24.061 → 2026.12.05 22:37 (연도가 넘어가도 헷갈리지 않게) */
const fullDt = (s: string) => `${s.slice(0, 10).replaceAll('-', '.')} ${s.slice(11, 16)}`
const KEYWORDS: KeywordOption[] = [
  { value: 'ANY', label: '클레임·주문·환불번호', placeholder: 'C20261205-… / 20261205-… / R20261205-… (앞부분만 넣어도 돼요)' },
]

// 취소·환불 목록 (카페24 "취소/교환/반품/환불" 참고). 지금은 관리자 결제 전액 취소만 생겨요. 반품·교환 단계에서 같은 화면에 붙여요
export default function AdminClaimsPage() {
  const [query, setQuery] = useOrderQuery()
  const [data, setData] = useState<Page<ClaimRow> | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const queryKey = JSON.stringify(query)

  useEffect(() => {
    let alive = true
    fetchClaims(JSON.parse(queryKey)).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.problems : ['목록을 불러오지 못했어요']) } },
    )
    return () => { alive = false }
  }, [queryKey])

  const rows = data?.items ?? []
  return (
    <section>
      <h1 className="admin-title">취소·환불</h1>
      <SearchPanel query={query} onSearch={setQuery} dateLabel="접수일" keywordOptions={KEYWORDS} />
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead>
            <tr>
              <th>접수일 / 클레임번호</th>
              <th>주문번호</th>
              <th>구분</th>
              <th>사유</th>
              <th>접수</th>
              <th>환불</th>
              <th className="num">환불 금액</th>
              <th>환불 완료</th>
              <th>상태</th>
            </tr>
          </thead>
          <tbody>
            {data && rows.length === 0 && <tr><td colSpan={9} className="admin-empty">취소·환불 내역이 없어요.</td></tr>}
            {rows.map((r) => (
              <tr key={r.claimNo}>
                <td>{shortDt(r.requestedAt)}<br /><span className="mono">{r.claimNo}</span></td>
                <td className="mono">{r.orderNo}<br /><small className="admin-muted">상품 {r.itemCount}개</small></td>
                <td>{TYPE[r.claimType] ?? r.claimType}</td>
                <td>{r.reasonName ?? '-'}{r.detail && <small className="admin-muted issue-memo">{r.detail}</small>}</td>
                <td>{REQUESTER[r.requesterType] ?? r.requesterType}{r.requesterName && <><br /><small className="admin-muted">{r.requesterName}</small></>}</td>
                <td>{r.refundNo
                  ? <><span className="mono">{r.refundNo}</span><br /><small className="admin-muted">{REFUND_STATUS_LABEL[r.refundStatus ?? ''] ?? r.refundStatus}</small></>
                  : '-'}</td>
                <td className="num">{r.refundAmount === null ? '-' : won(r.refundAmount)}</td>
                <td>{r.refundCompletedAt ? fullDt(r.refundCompletedAt) : <small className="admin-muted">-</small>}</td>
                <td><span className="ship-status">{STATUS[r.claimStatus] ?? r.claimStatus}</span></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => setQuery({ page: p })} />}
      <p className="admin-muted">환불 실패·응답 없음은 <Link to="/admin/payments">결제 확인</Link>에서 다시 보내요.</p>
    </section>
  )
}
