import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { can } from '../api/admin'
import { Link, useNavigate } from 'react-router'
import { ApiError } from '../api/auth'
import { fetchDashboard, type Dashboard } from '../api/adminOrder'
import { fetchOverview, fetchToday, STATS_ROLES, type Kpi, type Overview, type Today } from '../api/stats'
import { ORDER_KEYWORDS } from './orderQuery'
import { useAdmin } from './useAdmin'
import { Donut, TrendChart } from './dashCharts'
import { average, shortWon } from './dashUtil'
import IntegrityCard from './IntegrityCard'

// 메인 대시보드 (관리자 로그인 뒤 처음 보는 화면)
// 위에서부터: 기간 탭(오늘·이번 달·올해) → 핵심 숫자 4개(지난 기간 같은 시점과 비교 ▲▼) → 오늘의 할 일 → 시간대·일·월별 그래프 → 분류·결제 수단 도넛 → 많이 팔린 상품
// 매출 숫자는 통계를 볼 수 있는 역할(최고 관리자·재무·마케팅·상품MD)에게만, 할 일은 주문을 보는 역할 모두에게 보여요. 1분마다 새로 읽어요
const won = (n: number) => n.toLocaleString('ko-KR')
type Period = 'DAY' | 'MONTH' | 'YEAR'
const PERIODS: { key: Period; tab: string; cur: string; prev: string; since: string; unit: string }[] = [
  { key: 'DAY', tab: '오늘', cur: '오늘', prev: '어제', since: '어제 이 시각까지', unit: '시' },
  { key: 'MONTH', tab: '이번 달', cur: '이번 달', prev: '지난달', since: '지난달 같은 날 이 시각까지', unit: '일' },
  { key: 'YEAR', tab: '올해 누적', cur: '올해', prev: '작년', since: '작년 같은 날 이 시각까지', unit: '월' },
]
const REFRESH_MS = 60_000

/** 핵심 숫자 한 칸: 값 + 지난 기간 같은 시점과 비교. lowerIsGood = 환불처럼 줄어야 좋은 숫자 */
function KpiTile({ label, cur, prev, unit, since, lowerIsGood = false, note }: {
  label: string; cur: number; prev: number; unit: string; since: string; lowerIsGood?: boolean; note?: string
}) {
  const diff = cur - prev
  let delta
  if (prev === 0) delta = <span className="kpi-delta flat">비교 안 함 (지난 기간 0{unit})</span>
  else if (diff === 0) delta = <span className="kpi-delta flat">– 변화 없음</span>
  else {
    const good = lowerIsGood ? diff < 0 : diff > 0
    const pct = Math.abs((diff / prev) * 100)
    delta = (
      <span className={good ? 'kpi-delta good' : 'kpi-delta bad'}>
        {diff > 0 ? '▲' : '▼'} {pct >= 10 ? Math.round(pct) : pct.toFixed(1)}% <small>({diff > 0 ? '+' : '−'}{won(Math.abs(diff))}{unit})</small>
      </span>
    )
  }
  return (
    <div className="kpi">
      <span className="kpi-label">{label}{note && <small> {note}</small>}</span>
      <b className="kpi-value">{won(cur)}<small>{unit}</small></b>
      {delta}
      {prev !== 0 && <span className="kpi-since">{since} {won(prev)}{unit}</span>}
    </div>
  )
}

export default function AdminOrderDashboardPage() {
  const { me } = useAdmin()
  const canStats = can(me, STATS_ROLES)
  const [period, setPeriod] = useState<Period>('DAY')
  const [d, setD] = useState<Dashboard | null>(null)
  const [today, setToday] = useState<Today | null>(null)
  const [ov, setOv] = useState<Overview | null>(null)
  const [updatedAt, setUpdatedAt] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [statsError, setStatsError] = useState(false)
  const [keyType, setKeyType] = useState('ORDER_NO')
  const [keyword, setKeyword] = useState('')
  const navigate = useNavigate()
  const P = PERIODS.find((x) => x.key === period)!

  const load = useCallback(() => {
    fetchDashboard().then((x) => { setD(x); setError(null) }, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요'))
    const stamp = () => setUpdatedAt(new Date().toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit', second: '2-digit' }))
    if (!canStats) { stamp(); return }
    Promise.all([fetchOverview(period), fetchToday()]).then(([o, t]) => {
      setOv(o)
      setToday(t)
      setStatsError(false)
      stamp()
    }, () => setStatsError(true))   // 매출은 못 불러와도 할 일은 보여요
  }, [canStats, period])

  // 처음 + 기간을 바꿀 때 바로, 그 뒤 1분마다 (다른 탭을 보고 있으면 쉬어요)
  useEffect(() => {
    load()
    const id = window.setInterval(() => { if (!document.hidden) load() }, REFRESH_MS)
    return () => window.clearInterval(id)
  }, [load])

  const find = (e: FormEvent) => {
    e.preventDefault()
    const k = keyword.trim()
    if (k) navigate(`/admin/orders/all?keywordType=${keyType}&keyword=${encodeURIComponent(k)}`)
  }

  const tile = (label: string, n: number | undefined, to: string, alert = false, note?: string) => (
    <Link to={to} className={alert && n ? 'todo-tile alert' : 'todo-tile'}>
      <span>{label}</span>
      <b>{n ?? '-'}</b>
      {note && <small>{note}</small>}
    </Link>
  )
  const showOv = ov && ov.period === period ? ov : null   // 탭을 막 바꿨을 때 이전 기간 숫자를 섞어 보여 주지 않아요
  const cur: Kpi | undefined = showOv?.cur
  const prev: Kpi | undefined = showOv?.prev
  const topMax = Math.max(1, ...(showOv?.top ?? []).map((r) => r.amount))

  return (
    <section>
      <div className="dash-top">
        <h1 className="admin-title">주문 대시보드</h1>
        <form className="dash-search" onSubmit={find} role="search">
          <select value={keyType} onChange={(e) => setKeyType(e.target.value)} aria-label="검색 기준">
            {ORDER_KEYWORDS.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
          <input value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder={ORDER_KEYWORDS.find((o) => o.value === keyType)?.placeholder} />
          <button type="submit" aria-label="검색">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"><circle cx="11" cy="11" r="7" /><path d="M20 20l-3.5-3.5" /></svg>
          </button>
        </form>
      </div>
      {error && <div className="form-error"><p>{error}</p></div>}

      {canStats && (
        <>
          <div className="dash-bar">
            <div className="seg" role="tablist" aria-label="기간">
              {PERIODS.map((x) => (
                <button key={x.key} type="button" role="tab" aria-selected={period === x.key} className={period === x.key ? 'on' : ''} onClick={() => setPeriod(x.key)}>{x.tab}</button>
              ))}
            </div>
            <span className="dash-live">
              <i className="live-dot" aria-hidden="true" />
              {updatedAt ? `${updatedAt} 기준 · 1분마다 새로고침` : '불러오는 중…'}
              <button type="button" className="dash-reload" onClick={load} aria-label="지금 새로고침">↻</button>
            </span>
          </div>
          {statsError && <div className="form-error"><p>매출 숫자를 불러오지 못했어요. 1분 뒤 다시 시도해요.</p></div>}

          <div className="kpi-row">
            <KpiTile label="실결제 금액" note="(할인·적립금 뺀 값)" cur={cur?.paid ?? 0} prev={prev?.paid ?? 0} unit="원" since={P.since} />
            <KpiTile label="결제 주문" cur={cur?.orders ?? 0} prev={prev?.orders ?? 0} unit="건" since={P.since} />
            <KpiTile label="객단가" note="(주문 1건 평균)" cur={cur?.avgOrder ?? 0} prev={prev?.avgOrder ?? 0} unit="원" since={P.since} />
            <KpiTile label="환불 금액" cur={cur?.refunded ?? 0} prev={prev?.refunded ?? 0} unit="원" since={P.since} lowerIsGood />
          </div>
        </>
      )}

      <div className="todo-card">
        <h2>오늘의 할 일 <small>숫자를 누르면 그 목록으로 가요</small></h2>
        <div className="todo-grid">
          {tile('배송 준비중', d?.toPrepare, '/admin/orders/prepare')}
          {tile('배송 보류', d?.onHold, '/admin/orders/prepare?tab=HOLD')}
          {tile('배송 대기', d?.waiting, '/admin/orders/waiting', false, '출고 수')}
          {tile('배송 중', d?.shipping, '/admin/orders/shipping', false, '배송 수')}
          {tile('오늘 출고 기한', d?.dueToday, '/admin/orders/prepare', true)}
          {tile('출고 기한 넘김', d?.overdue, '/admin/orders/prepare', true, '법정 3영업일')}
          {tile('결제 확인 필요', d?.paymentUnknown, '/admin/payments', true)}
          {tile('배송 점검 필요', d?.deliveryIssue, '/admin/orders/shipping?tab=ISSUE', true, '미수령·집하 지연·정체')}
        </div>
      </div>

      {canStats && showOv && (
        <>
          <div className="todo-card">
            <h2>
              {P.cur} {P.unit === '시' ? '시간대별' : P.unit === '일' ? '일별' : '월별'} 실결제
              <small>
                <span className="lg"><i className="sw" style={{ background: '#257de0' }} />{P.cur}</span>
                {showOv.series.some((x) => (x.prev ?? 0) > 0) ? <span className="lg"><i className="sw line" />{P.prev}(전체)</span> : <span className="lg">{P.prev} 기록 없음</span>}
                <span className="lg"><i className="sw dash" />{P.unit === '시' ? '시간' : P.unit === '일' ? '하루' : '한 달'} 평균 {shortWon(average(showOv.series))}원</span>
              </small>
            </h2>
            <TrendChart points={showOv.series} unit={P.unit} curName={P.cur} prevName={P.prev} />
            <p className="admin-muted viz-note">가로축: {P.unit === '시' ? '시(0~23시)' : P.unit === '일' ? '날짜' : '월'} · 세로축: 실결제(원) · 막대에 마우스를 올리면 금액이 보여요</p>
          </div>

          <div className="dash-grid">
            <div className="todo-card">
              <h2>분류별 판매 <small>{P.cur} · 취소·반품 뺀 상품 금액</small></h2>
              <Donut items={showOv.categories} label={`${P.cur} 분류별 판매 비율`} />
            </div>
            <div className="todo-card">
              <h2>결제 수단별 <small>{P.cur} · 실결제</small></h2>
              <Donut items={showOv.methods} label={`${P.cur} 결제 수단별 비율`} />
            </div>
          </div>

          <div className="todo-card">
            <h2>{P.cur} 많이 팔린 상품 <small>판매 수량 순 · <Link to="/admin/stats">통계에서 더 보기</Link></small></h2>
            {showOv.top.length === 0 ? <p className="admin-muted">이 기간에 팔린 상품이 아직 없어요.</p> : (
              <table className="top-table">
                <thead><tr><th>순위</th><th>상품</th><th className="num">수량</th><th>판매 금액</th></tr></thead>
                <tbody>
                  {showOv.top.map((r) => (
                    <tr key={r.rank + r.productCode}>
                      <td className="rk">{r.rank}</td>
                      <td className="nm">{r.productName}<small>{r.option}</small></td>
                      <td className="num">{won(r.quantity)}개</td>
                      <td className="bar-cell">
                        <span className="cell-bar"><i style={{ width: `${Math.max(2, Math.round((r.amount / topMax) * 100))}%` }} /></span>
                        <span className="amt">{won(r.amount)}원</span>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </>
      )}

      {canStats && today && (
        <div className="todo-card">
          <h2>오늘 처리한 일</h2>
          <div className="todo-grid">
            <div className="todo-tile done"><span>결제 완료</span><b>{today.paidCount}</b></div>
            <div className="todo-tile done"><span>출고(집하)</span><b>{today.shipped}</b></div>
            <div className="todo-tile done"><span>배송 완료</span><b>{today.delivered}</b></div>
            <div className="todo-tile done"><span>취소·교환·반품 접수</span><b>{today.claims}</b></div>
          </div>
        </div>
      )}
      {me?.superAdmin && <IntegrityCard />}
      <p className="admin-muted">
        {canStats && '비교(▲▼)는 지난 기간의 같은 시점까지와 견줘요. 실결제는 결제일, 환불은 환불 완료일 기준이에요. '}
        할 일 숫자는 주문 수예요(배송 대기는 출고 수, 배송 중은 배송 수). 출고 기한은 결제일 + 3법정영업일이에요(전자상거래법 15조①, 검증 필요).
      </p>
    </section>
  )
}
