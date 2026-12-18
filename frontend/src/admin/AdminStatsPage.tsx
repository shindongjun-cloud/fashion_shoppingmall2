import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import {
  fetchBuyers, fetchCartRank, fetchCategoryRank, fetchClaimRank, fetchProductRank, fetchSales, fetchToday,
  type BuyerRow, type CategoryRankRow, type ClaimRankRow, type RankRow, type SalesRow, type Today,
} from '../api/stats'
import { daysAgo, monthsAgo, shortDt, won, ymd } from './orderQuery'

/** 빼는 금액(쿠폰·적립금·환불): 0이면 "-0원" 대신 "0원" */
const minus = (n: number) => (n ? '-' : '') + won(n)
const MEMBER_STATUS: Record<string, string> = { ACTIVE: '정상', SUSPENDED: '이용 정지', WITHDRAW_REQUESTED: '탈퇴 신청', WITHDRAWN: '탈퇴' }

const TABS = [
  { value: 'today', label: '통계 대시보드' }, { value: 'sales', label: '매출 분석' }, { value: 'products', label: '상품 분석' },
  { value: 'carts', label: '장바구니 분석' }, { value: 'buyers', label: '구매액 상위 회원' },
]
const PRESETS = [
  { label: '오늘', from: () => ymd(new Date()) }, { label: '7일', from: () => daysAgo(6) }, { label: '1개월', from: () => monthsAgo(1) },
  { label: '3개월', from: () => monthsAgo(3) }, { label: '1년', from: () => monthsAgo(12) },
  { label: '올해', from: () => ymd(new Date()).slice(0, 4) + '-01-01' },   // 1월 1일부터 (운영 시작 2026-01-01에 맞춰 보기)
]

// 통계 (카페24 "통계 대시보드·매출 분석·판매 상품 순위·장바구니 분석·구매액 상위 회원" 참고). 운영 참고용이에요
export default function AdminStatsPage() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') ?? 'today'
  return (
    <section>
      <h1 className="admin-title">통계</h1>
      <div className="order-tabs" role="tablist">
        {TABS.map((t) => <button key={t.value} type="button" className={tab === t.value ? 'on' : ''} onClick={() => setParams(t.value === 'today' ? {} : { tab: t.value })}>{t.label}</button>)}
      </div>
      {tab === 'today' && <TodayReport />}
      {tab === 'sales' && <Sales />}
      {tab === 'products' && <Products />}
      {tab === 'carts' && <Carts />}
      {tab === 'buyers' && <Buyers />}
      <p className="admin-muted">통계는 쇼핑몰 운영 참고용이에요. 세무 신고 자료로 쓰지 않아요. 결제 금액은 결제일, 환불 금액은 취소 완료일 기준이에요. [1년]은 오늘부터 12개월 전, [올해]는 1월 1일부터예요.</p>
    </section>
  )
}

function useLoad<T>(fn: () => Promise<T>, deps: unknown[]): [T | null, string | null] {
  const [data, setData] = useState<T | null>(null)
  const [err, setErr] = useState<string | null>(null)
  useEffect(() => {
    let alive = true
    fn().then((d) => { if (alive) { setData(d); setErr(null) } }, (e) => { if (alive) setErr(e instanceof ApiError ? e.problems.join(' / ') : '불러오지 못했어요') })
    return () => { alive = false }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps)
  return [data, err]
}

function Period({ from, to, onChange }: { from: string; to: string; onChange: (f: string, t: string) => void }) {
  return (
    <div className="stats-period">
      {PRESETS.map((p) => <button key={p.label} type="button" className="btn-sub small" onClick={() => onChange(p.from(), ymd(new Date()))}>{p.label}</button>)}
      <input type="date" value={from} onChange={(e) => onChange(e.target.value, to)} aria-label="시작일" /> ~
      <input type="date" value={to} onChange={(e) => onChange(from, e.target.value)} aria-label="끝일" />
    </div>
  )
}

function TodayReport() {
  const [d, err] = useLoad<Today>(fetchToday, [])
  if (err) return <p className="form-error">{err}</p>
  if (!d) return <p className="admin-muted">불러오는 중…</p>
  const max = Math.max(1, ...d.last7.map((x) => x.net))
  return (
    <>
      <div className="stats-today">
        <div className="stats-card main">
          <h2>오늘의 순매출 <small>{d.date}</small></h2>
          <strong>{won(d.net)}</strong>
          <dl>
            <dt>결제 금액</dt><dd>{won(d.paid)}</dd><dt>환불 금액</dt><dd>{won(d.refunded)}</dd>
            <dt>결제 건수</dt><dd>{d.paidCount}</dd><dt>교환·반품 신청</dt><dd>{d.claims}</dd>
            <dt>배송 시작</dt><dd>{d.shipped}</dd><dt>배송 완료</dt><dd>{d.delivered}</dd>
          </dl>
        </div>
        <div className="stats-card">
          <h2>최근 8일 순매출 <small>직전 7일 평균 {won(d.avg7)}</small></h2>
          <div className="stats-bars">
            {d.last7.map((x) => (
              <div key={x.date} title={`${x.date} 결제 ${won(x.paid)} · 환불 ${won(x.refunded)}`}>
                <i style={{ height: `${Math.max(0, (x.net / max) * 100)}%` }} className={x.date === d.date ? 'today' : ''} />
                <span>{x.date.slice(5)}</span><b>{x.net ? `${Math.round(x.net / 1000).toLocaleString()}천` : '0'}</b>
              </div>
            ))}
          </div>
        </div>
      </div>
      <div className="stats-today">
        <div className="stats-card"><h2>오늘 상품 판매량 TOP 10</h2><RankTable rows={d.topToday} unit="개" amountLabel="결제 금액" /></div>
        <div className="stats-card"><h2>장바구니 담긴 순위 TOP 10</h2><RankTable rows={d.topCart} unit="개" amountLabel="담은 회원" plain /></div>
      </div>
    </>
  )
}

function RankTable({ rows, unit, amountLabel, plain }: { rows: RankRow[]; unit: string; amountLabel: string; plain?: boolean }) {
  if (rows.length === 0) return <p className="admin-empty">데이터가 없어요.</p>
  return (
    <div className="table-wrap">
      <table className="admin-table">
        <thead><tr><th>No.</th><th>상품명</th><th>옵션</th><th>수량</th><th>{amountLabel}</th></tr></thead>
        <tbody>
          {rows.map((r) => (
            <tr key={`${r.rank}-${r.productCode}`}>
              <td>{r.rank}</td><td><Link to={`/admin/products/${encodeURIComponent(r.productCode)}`}>{r.productName}</Link></td>
              <td>{r.option}</td><td className="num">{r.quantity.toLocaleString()}{unit}</td><td className="num">{plain ? `${r.amount}명` : won(r.amount)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function Sales() {
  const [unit, setUnit] = useState('DAY')
  const [from, setFrom] = useState(() => daysAgo(6))
  const [to, setTo] = useState(() => ymd(new Date()))
  const [rows, err] = useLoad<SalesRow[]>(() => fetchSales(unit, from, to), [unit, from, to])
  const sum = (k: keyof SalesRow) => (rows ?? []).reduce((a, r) => a + (r[k] as number), 0)
  return (
    <>
      <div className="inventory-bar">
        <select value={unit} onChange={(e) => setUnit(e.target.value)} aria-label="단위">
          <option value="DAY">일별</option><option value="WEEK">주별</option><option value="MONTH">월별</option><option value="METHOD">결제 수단별</option>
        </select>
        <Period from={from} to={to} onChange={(f, t) => { setFrom(f); setTo(t) }} />
      </div>
      {err && <p className="form-error">{err}</p>}
      {rows && (
        <div className="table-wrap">
          <table className="admin-table">
            <thead><tr><th>{unit === 'METHOD' ? '결제 수단' : unit === 'WEEK' ? '주(월요일)' : '기간'}</th><th>주문</th><th>상품 수</th><th>상품 금액</th><th>쿠폰</th><th>적립금</th><th>배송비</th><th>결제 금액</th><th>환불 금액</th><th>순매출</th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.period}>
                  <td>{r.period}</td><td className="num">{r.orders}</td><td className="num">{r.items}</td><td className="num">{won(r.itemsTotal)}</td>
                  <td className="num">{minus(r.coupon)}</td><td className="num">{minus(r.point)}</td><td className="num">{won(r.shipping)}</td>
                  <td className="num">{won(r.paid)}</td><td className="num bad">{minus(r.refunded)}</td><td className="num"><b>{won(r.net)}</b></td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr><th>합계</th><td className="num">{sum('orders')}</td><td className="num">{sum('items')}</td><td className="num">{won(sum('itemsTotal'))}</td>
                <td className="num">{minus(sum('coupon'))}</td><td className="num">{minus(sum('point'))}</td><td className="num">{won(sum('shipping'))}</td>
                <td className="num">{won(sum('paid'))}</td><td className="num bad">{minus(sum('refunded'))}</td><td className="num"><b>{won(sum('net'))}</b></td></tr>
            </tfoot>
          </table>
        </div>
      )}
    </>
  )
}

function Products() {
  const [view, setView] = useState('rank')
  const [from, setFrom] = useState(() => daysAgo(6))
  const [to, setTo] = useState(() => ymd(new Date()))
  const [kw, setKw] = useState('')
  const [keyword, setKeyword] = useState('')
  const [rows, err] = useLoad<RankRow[]>(() => fetchProductRank(from, to, keyword), [from, to, keyword])
  return (
    <>
      <div className="inventory-bar">
        <Period from={from} to={to} onChange={(f, t) => { setFrom(f); setTo(t) }} />
        <form className="scan-form" onSubmit={(e) => { e.preventDefault(); setKeyword(kw.trim()) }}>
          <input value={kw} onChange={(e) => setKw(e.target.value)} placeholder="상품명·상품 코드" /><button type="submit" className="btn-dark">검색</button>
        </form>
      </div>
      <div className="order-tabs sub">
        {[['rank', '판매 상품 순위'], ['category', '분류별 판매 순위'], ['claim', '취소·반품 순위']].map(([v, l]) => (
          <button key={v} type="button" className={view === v ? 'on' : ''} onClick={() => setView(v)}>{l}</button>
        ))}
      </div>
      {view === 'rank' && <>
        <p className="admin-muted">결제된 물건 기준이에요. 취소·반품된 물건은 빼요.</p>
        {err && <p className="form-error">{err}</p>}
        {rows && <RankTable rows={rows} unit="개" amountLabel="결제 금액" />}
      </>}
      {view === 'category' && <CategoryRank from={from} to={to} />}
      {view === 'claim' && <ClaimRank from={from} to={to} />}
    </>
  )
}

function CategoryRank({ from, to }: { from: string; to: string }) {
  const [rows, err] = useLoad<CategoryRankRow[]>(() => fetchCategoryRank(from, to), [from, to])
  const max = Math.max(1, ...(rows ?? []).map((r) => r.quantity))
  return (
    <>
      <p className="admin-muted">결제된 물건을 상품 분류(가장 아래 분류)별로 모았어요. 취소·반품된 물건은 빼요.</p>
      {err && <p className="form-error">{err}</p>}
      {rows && (rows.length === 0 ? <p className="admin-empty">데이터가 없어요.</p> : (
        <div className="admin-table-wrap">
          <table className="admin-table">
            <thead><tr><th>순위</th><th>분류</th><th className="num">판매 수량</th><th style={{ width: '30%' }}></th><th className="num">결제 금액</th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.categoryId}>
                  <td>{r.rank}</td><td>{r.categoryName}</td><td className="num">{r.quantity.toLocaleString()}개</td>
                  <td><span className="rank-bar" style={{ width: `${(r.quantity / max) * 100}%` }} /></td>
                  <td className="num">{won(r.amount)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
    </>
  )
}

function ClaimRank({ from, to }: { from: string; to: string }) {
  const [by, setBy] = useState('QTY')
  const [rows, err] = useLoad<ClaimRankRow[]>(() => fetchClaimRank(from, to, by), [from, to, by])
  return (
    <>
      <div className="list-tools" style={{ justifyContent: 'space-between', marginBottom: 8 }}>
        <p className="admin-muted" style={{ margin: 0 }}>기간 안에 접수된 취소·반품 수예요(교환은 빼요). 비율 = (취소+반품) ÷ 같은 기간 판매 수.</p>
        <select value={by} onChange={(e) => setBy(e.target.value)} aria-label="정렬">
          <option value="QTY">취소·반품 많은 순</option><option value="RATE">비율 높은 순 (판매 3개 이상)</option>
        </select>
      </div>
      {err && <p className="form-error">{err}</p>}
      {rows && (rows.length === 0 ? <p className="admin-empty">기간 안에 접수된 취소·반품이 없어요.</p> : (
        <div className="admin-table-wrap">
          <table className="admin-table">
            <thead><tr><th>순위</th><th>상품 코드</th><th>상품명</th><th className="num">판매</th><th className="num">취소</th><th className="num">반품</th><th className="num">취소·반품 비율</th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.productCode}>
                  <td>{r.rank}</td><td className="mono"><Link to={`/admin/products/${r.productCode}`}>{r.productCode}</Link></td><td>{r.productName}</td>
                  <td className="num">{r.sold}</td><td className="num">{r.canceled}</td><td className="num">{r.returned}</td>
                  <td className={`num ${r.rate >= 20 ? 'bad' : ''}`}>{r.rate}%</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
    </>
  )
}

function Carts() {
  const [rows, err] = useLoad<RankRow[]>(fetchCartRank, [])
  return (
    <>
      <p className="admin-muted">지금 장바구니에 담겨 있는 수량이에요(옵션별). 담은 회원 수가 많은데 판매가 적으면 가격·재고를 확인해 보세요.</p>
      {err && <p className="form-error">{err}</p>}
      {rows && <RankTable rows={rows} unit="개" amountLabel="담은 회원" plain />}
    </>
  )
}

function Buyers() {
  const [from, setFrom] = useState(() => monthsAgo(3))
  const [to, setTo] = useState(() => ymd(new Date()))
  const [rows, err] = useLoad<BuyerRow[]>(() => fetchBuyers(from, to), [from, to])
  return (
    <>
      <div className="inventory-bar"><Period from={from} to={to} onChange={(f, t) => { setFrom(f); setTo(t) }} /></div>
      {err && <p className="form-error">{err}</p>}
      {rows && (rows.length === 0 ? <p className="admin-empty">데이터가 없어요.</p> : (
        <div className="table-wrap">
          <table className="admin-table">
            <thead><tr><th>순위</th><th>회원</th><th>상태</th><th>주문</th><th>결제</th><th>환불</th><th>순구매액</th><th>마지막 결제</th></tr></thead>
            <tbody>
              {rows.map((b) => (
                <tr key={b.memberId}>
                  <td>{b.rank}</td><td><Link to={`/admin/points?member=${b.memberId}`}>{b.name ?? '-'} #{b.memberId}</Link></td><td>{MEMBER_STATUS[b.status] ?? b.status}</td>
                  <td className="num">{b.orders}</td><td className="num">{won(b.paid)}</td><td className="num bad">{minus(b.refunded)}</td>
                  <td className="num"><b>{won(b.net)}</b></td><td>{b.lastPaidAt && shortDt(b.lastPaidAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
    </>
  )
}
