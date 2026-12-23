import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { fetchPaymentCancels, fetchRefunds, type CancelRow, type Page, type RefundPage } from '../api/admin'
import { ApiError } from '../api/auth'
import { daysAgo, shortDt } from './orderQuery'
import { Pager } from './orderUi'
import RefundWorkPanel from './RefundWorkPanel'
import { ListHead, PeriodField, SearchBox, SearchRow } from './searchUi'

// 환불 관리 (카페24 "환불 관리 · 관리자 환불 관리 · 카드 취소 조회" 참고). 읽기만 하는 화면이에요.
// 환불 실행·재시도는 "취소·환불 관리"·"결제 확인" 화면, 계좌 송금(직접 송금·지연배상금)·추가 환불 승인은 "계좌 송금 처리" 탭에서 해요. 계좌번호는 가린 값만 보여요.
// 무통장·가상계좌·현금영수증은 설계에서 뺐어요(결제는 카드·간편결제만)
const TABS: [string, string, keyof RefundPage['counts']][] = [
  ['ALL', '전체', 'all'], ['BEFORE', '환불 전', 'before'], ['DONE', '환불 완료', 'done'], ['TRANSFER', '계좌 송금 환불', 'transfer'], ['CANCELED', '환불 취소', 'canceled'],
]

export default function AdminRefundsPage() {
  const [params, setParams] = useSearchParams()
  const view = params.get('view') === 'CANCELS' ? 'CANCELS' : params.get('view') === 'WORK' ? 'WORK' : 'REFUNDS'
  const tab = params.get('tab') ?? 'ALL'
  const [f, setF] = useState({ from: params.get('from') ?? daysAgo(29), to: params.get('to') ?? daysAgo(0), keyword: params.get('keyword') ?? '' })
  const [refunds, setRefunds] = useState<RefundPage | null>(null)
  const [cancels, setCancels] = useState<Page<CancelRow> | null>(null)
  const [error, setError] = useState<string | null>(null)
  const key = params.toString()

  useEffect(() => {
    const p = Object.fromEntries(new URLSearchParams(key))
    const q = { from: daysAgo(29), to: daysAgo(0), ...p }
    const fail = (e: unknown) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요')
    if (p.view === 'WORK') return
    if (p.view === 'CANCELS') fetchPaymentCancels(q).then((d) => { setCancels(d); setError(null) }, fail)
    else fetchRefunds(q).then((d) => { setRefunds(d); setError(null) }, fail)
  }, [key])

  const apply = (over: Record<string, string> = {}) => {
    const next: Record<string, string> = {}
    Object.entries({ ...f, view: view === 'REFUNDS' ? '' : view, tab: tab === 'ALL' ? '' : tab, ...over }).forEach(([k, v]) => { if (v) next[k] = v })
    setParams(next)
  }

  return (
    <section>
      <h1 className="admin-title">환불 관리</h1>
      <div className="order-tabs">
        <button type="button" className={view === 'REFUNDS' ? 'on' : ''} onClick={() => apply({ view: '', tab: '', page: '' })}>환불 내역</button>
        <button type="button" className={view === 'CANCELS' ? 'on' : ''} onClick={() => apply({ view: 'CANCELS', tab: '', page: '' })}>결제 취소 조회</button>
        <button type="button" className={view === 'WORK' ? 'on' : ''} onClick={() => apply({ view: 'WORK', tab: '', page: '' })}>계좌 송금 처리</button>
      </div>
      {view === 'WORK' ? <RefundWorkPanel /> : <>
      <SearchBox onSearch={() => apply({ page: '' })} onReset={() => { setF({ from: daysAgo(29), to: daysAgo(0), keyword: '' }); apply({ from: '', to: '', keyword: '', page: '' }) }}>
        <SearchRow label={view === 'CANCELS' ? '기간 (취소 요청일)' : '기간 (환불 접수일)'}>
          <PeriodField from={f.from} to={f.to} onChange={(a, b) => setF({ ...f, from: a, to: b })} />
        </SearchRow>
        <SearchRow label="검색어" help={view === 'CANCELS' ? '주문번호 앞부분' : '환불번호 · 주문번호 앞부분'}>
          <input className="order-keyword" value={f.keyword} onChange={(e) => setF({ ...f, keyword: e.target.value })} />
        </SearchRow>
      </SearchBox>
      {error && <div className="form-error"><p>{error}</p></div>}

      {view === 'REFUNDS' ? <>
        <div className="order-tabs sub">
          {TABS.map(([v, l, k]) => (
            <button key={v} type="button" className={tab === v ? 'on' : ''} onClick={() => apply({ tab: v === 'ALL' ? '' : v, page: '' })}>
              {l} <b>{refunds ? refunds.counts[k] : '-'}</b>
            </button>
          ))}
        </div>
        <ListHead total={refunds?.page.total ?? null} />
        <div className="admin-table-wrap">
          <table className="admin-table">
            <thead><tr><th>접수일</th><th>환불번호</th><th>주문번호</th><th>주문자</th><th>구분</th><th className="num">환불 금액</th>
              <th>환불 방법</th><th>환불 계좌</th><th>환불 기한</th><th>상태</th><th>완료일</th></tr></thead>
            <tbody>
              {refunds?.page.items.map((r) => (
                <tr key={r.refundNo}>
                  <td data-label="접수일">{shortDt(r.createdAt)}</td>
                  <td data-label="환불번호" className="mono">{r.refundNo}</td>
                  <td data-label="주문번호"><Link className="mono" to={`/admin/orders/all?keywordType=ORDER_NO&keyword=${r.orderNo}`}>{r.orderNo}</Link>
                    {r.claimNo && <small className="admin-muted"> · <Link to={`/admin/claims?keywordType=ANY&keyword=${r.claimNo}`}>{r.claimNo}</Link></small>}</td>
                  <td data-label="주문자">{r.ordererName ?? '-'}</td>
                  <td data-label="구분">{r.refundType}</td>
                  <td data-label="환불 금액" className="num">{r.amount.toLocaleString()}원</td>
                  <td data-label="환불 방법">{r.method}{r.method === '결제 취소' && r.pgCanceled !== r.amount && <small className="admin-muted"> (취소 완료 {r.pgCanceled.toLocaleString()}원)</small>}</td>
                  <td data-label="환불 계좌">{r.accountMasked ? `${r.bankName ?? ''} ${r.accountMasked}` : '-'}</td>
                  <td data-label="환불 기한" className={r.delayDays > 0 ? 'fault-seller' : undefined}>{r.dueDate ?? '-'}{r.delayDays > 0 && ` (${r.delayDays}일 지연)`}</td>
                  <td data-label="상태">{r.status}</td>
                  <td data-label="완료일">{r.completedAt ? shortDt(r.completedAt) : '-'}</td>
                </tr>
              ))}
              {refunds && refunds.page.items.length === 0 && <tr><td colSpan={11} className="admin-empty">검색된 환불 내역이 없어요.</td></tr>}
            </tbody>
          </table>
        </div>
        {refunds && <Pager page={refunds.page.page} totalPages={refunds.page.totalPages} onGo={(p) => apply({ page: String(p) })} />}
        <p className="admin-muted">환불 기한 = 반품 도착·취소 확정일부터 3영업일(전자상거래법 18조, 검증 필요). 넘기면 지연 이자가 붙어요.</p>
      </> : <>
        <ListHead total={cancels?.total ?? null} />
        <div className="admin-table-wrap">
          <table className="admin-table">
            <thead><tr><th>결제일</th><th>취소일</th><th>주문번호</th><th>주문자</th><th>결제 수단</th><th>결제 키</th><th className="num">취소 금액</th>
              <th>취소 구분</th><th>상태</th><th>요청</th><th>환불번호</th></tr></thead>
            <tbody>
              {cancels?.items.map((c, i) => (
                <tr key={i}>
                  <td data-label="결제일">{c.paidAt ? shortDt(c.paidAt) : '-'}</td>
                  <td data-label="취소일">{shortDt(c.canceledAt)}</td>
                  <td data-label="주문번호"><Link className="mono" to={`/admin/orders/all?keywordType=ORDER_NO&keyword=${c.orderNo}`}>{c.orderNo}</Link></td>
                  <td data-label="주문자">{c.ordererName ?? '-'}</td>
                  <td data-label="결제 수단">{c.method ?? '-'}</td>
                  <td data-label="결제 키" className="mono">{c.paymentKeyMasked ?? '-'}</td>
                  <td data-label="취소 금액" className="num">{c.amount.toLocaleString()}원</td>
                  <td data-label="취소 구분">{c.reasonType}{c.reason && <small className="admin-muted"> · {c.reason}</small>}</td>
                  <td data-label="상태">{c.status}</td>
                  <td data-label="요청">{c.requestedBy}</td>
                  <td data-label="환불번호" className="mono">{c.refundNo ?? '-'}</td>
                </tr>
              ))}
              {cancels && cancels.items.length === 0 && <tr><td colSpan={11} className="admin-empty">검색된 결제 취소 내역이 없어요.</td></tr>}
            </tbody>
          </table>
        </div>
        {cancels && <Pager page={cancels.page} totalPages={cancels.totalPages} onGo={(p) => apply({ page: String(p) })} />}
        <p className="admin-muted">토스 결제 취소 1건이 1줄이에요. 결제 키는 앞·뒤 일부만 보여요.</p>
      </>}
      </>}
    </section>
  )
}
