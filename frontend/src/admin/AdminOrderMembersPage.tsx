import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { fetchOrderMembers, type OrderMemberRow, type Page } from '../api/admin'
import { ApiError } from '../api/auth'
import { daysAgo, shortDt } from './orderQuery'
import { Pager } from './orderUi'
import { ListHead, PeriodField, SearchBox, SearchRow } from './searchUi'

const METHOD: Record<string, string> = { CARD: '카드', EASY_PAY: '간편결제' }

// 주문 회원 조회 (카페24 "주문회원 조회" 참고): 기간 안에 결제한 회원별 최근 주문·건수·금액. 구매 금액·건수 범위로 걸러요
// 회원 등급·결제업체·SMS·메일 보내기는 설계에 없어서 뺐어요
export default function AdminOrderMembersPage() {
  const [params, setParams] = useSearchParams()
  const init = (k: string, d = '') => params.get(k) ?? d
  const [f, setF] = useState({ from: init('from', daysAgo(29)), to: init('to', daysAgo(0)), minPaid: init('minPaid'), maxPaid: init('maxPaid'), minOrders: init('minOrders'), maxOrders: init('maxOrders') })
  const [data, setData] = useState<Page<OrderMemberRow> | null>(null)
  const [error, setError] = useState<string | null>(null)
  const key = params.toString()

  useEffect(() => {
    const p = Object.fromEntries(new URLSearchParams(key))
    fetchOrderMembers({ from: daysAgo(29), to: daysAgo(0), ...p }).then((d) => { setData(d); setError(null) },
      (e) => { setData(null); setError(e instanceof ApiError ? e.message : '불러오지 못했어요') })
  }, [key])

  const apply = (over: Record<string, string> = {}) => {
    const next: Record<string, string> = {}
    Object.entries({ ...f, sort: params.get('sort') ?? '', ...over }).forEach(([k, v]) => { if (v) next[k] = v })
    setParams(next)
  }
  const num = (v: string) => v.replace(/\D/g, '')

  return (
    <section>
      <h1 className="admin-title">주문 회원 조회</h1>
      <SearchBox onSearch={() => apply()} onReset={() => { setF({ from: daysAgo(29), to: daysAgo(0), minPaid: '', maxPaid: '', minOrders: '', maxOrders: '' }); setParams({}) }}>
        <SearchRow label="주문 기간" help="결제일 기준, 최대 1년">
          <PeriodField from={f.from} to={f.to} onChange={(a, b) => setF({ ...f, from: a, to: b })} />
        </SearchRow>
        <SearchRow label="구매 금액">
          <input className="short" value={f.minPaid} onChange={(e) => setF({ ...f, minPaid: num(e.target.value) })} inputMode="numeric" placeholder="0" /> 원 ~
          <input className="short" value={f.maxPaid} onChange={(e) => setF({ ...f, maxPaid: num(e.target.value) })} inputMode="numeric" placeholder="제한 없음" /> 원
        </SearchRow>
        <SearchRow label="구매 건수">
          <input className="short" value={f.minOrders} onChange={(e) => setF({ ...f, minOrders: num(e.target.value) })} inputMode="numeric" placeholder="1" /> 건 ~
          <input className="short" value={f.maxOrders} onChange={(e) => setF({ ...f, maxOrders: num(e.target.value) })} inputMode="numeric" placeholder="제한 없음" /> 건
        </SearchRow>
      </SearchBox>
      {error && <div className="form-error"><p>{error}</p></div>}
      <ListHead total={data?.total ?? null} unit="명">
        <select value={params.get('sort') ?? ''} onChange={(e) => apply({ sort: e.target.value })} aria-label="정렬">
          <option value="">최근 주문일 순</option>
          <option value="PAID_DESC">총 주문 금액 많은 순</option>
          <option value="ORDERS_DESC">주문 건수 많은 순</option>
        </select>
      </ListHead>
      <div className="admin-table-wrap">
        <table className="admin-table">
          <thead><tr><th>최근 주문일</th><th>회원번호</th><th>이름</th><th>이메일</th><th>최근 주문번호</th>
            <th className="num">주문 건수</th><th className="num">총 주문 금액</th><th className="num">환불</th><th>결제 수단</th><th>관련 내역</th></tr></thead>
          <tbody>
            {data?.items.map((r) => (
              <tr key={r.memberId}>
                <td data-label="최근 주문일">{shortDt(r.lastOrderAt)}</td>
                <td data-label="회원번호">#{r.memberId}{r.status !== 'ACTIVE' && <small className="admin-muted"> ({r.status === 'SUSPENDED' ? '정지' : '탈퇴'})</small>}</td>
                <td data-label="이름">{r.name ?? '-'}</td>
                <td data-label="이메일">{r.email ?? '-'}</td>
                <td data-label="최근 주문번호"><Link className="mono" to={`/admin/orders/all?keywordType=ORDER_NO&keyword=${r.lastOrderNo}`}>{r.lastOrderNo}</Link></td>
                <td data-label="주문 건수" className="num">{r.orders}</td>
                <td data-label="총 주문 금액" className="num">{r.paid.toLocaleString()}원</td>
                <td data-label="환불" className="num">{r.refunded ? `${r.refunded.toLocaleString()}원` : '-'}</td>
                <td data-label="결제 수단">{(r.methods ?? '').split(',').map((m) => METHOD[m] ?? m).join(', ') || '-'}</td>
                <td className="row-links"><Link to={`/admin/customers?q=${r.memberId}`}>회원</Link><Link to={`/admin/points?member=${r.memberId}`}>적립금</Link></td>
              </tr>
            ))}
            {data && data.items.length === 0 && <tr><td colSpan={10} className="admin-empty">검색된 주문 회원이 없어요</td></tr>}
          </tbody>
        </table>
      </div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => apply({ page: String(p) })} />}
      <p className="admin-muted">총 주문 금액 = 실결제 금액 합. 환불 = 결제 취소 완료 금액 합. 비회원 주문은 빠져요.</p>
    </section>
  )
}
