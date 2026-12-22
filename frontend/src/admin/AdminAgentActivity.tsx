import { useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import { getJson } from '../api/admin'

// AI 에이전트 요청 기록 (최고 관리자): 에이전트가 어디에 들렀고, 다음 행동까지 얼마나 걸렸는지
// 에이전트는 화면을 보지 않고 API만 불러요. 그래서 "한 요청에서 다음 요청까지 걸린 시간"이 머문 시간 역할이에요.
// 회원 개인정보는 받지 않아요(회원 연결 번호만). 기록은 30일 지나면 자동으로 지워져요
type Summary = { requests: number; failures: number; rejected: number; visits: number; addVisits: number; avgVisitSec: number | null; avgMs: number | null }
type ActionRow = { action: string; count: number; failures: number; avgMs: number | null }
type ProductRow = { rank: number; productCode: string; productName: string; views: number; addedAfter: number; avgStaySec: number | null }
type Step = {
  at: string; action: string; productCode: string | null; productName: string | null; skuCode: string | null; option: string | null; query: string | null
  status: number; rejected: boolean; durationMs: number; staySec: number | null
}
type Visit = { clientCode: string | null; serviceName: string | null; grantId: number | null; startedAt: string; seconds: number; requests: number; added: boolean; demo: boolean; steps: Step[] }
type Activity = {
  from: string; to: string; days: number; visitGapMin: number; viewToAddMin: number; keepDays: number; clients: { code: string; name: string }[]; summary: Summary
  actions: ActionRow[]; products: ProductRow[]; searches: { query: string; count: number }[]; visits: Visit[]; demoRows: number; truncated: boolean
}

const ACTION_LABEL: Record<string, string> = {
  SEARCH: '검색', PRODUCT: '상품 보기', CART_ADD: '장바구니 담기', CART_VIEW: '장바구니 보기', CART_REMOVE: '장바구니 빼기', TOKEN: '접근 토큰 받기',
}
const RANGES = [{ days: 1, label: '오늘' }, { days: 7, label: '최근 7일' }, { days: 30, label: '최근 30일' }]
const n = (v: number) => v.toLocaleString('ko-KR')
const rate = (a: number, b: number) => (b === 0 ? '-' : `${Math.round((a / b) * 100)}%`)
/** 초 → "45초", "2분 5초", "1시간 3분" */
function dur(sec: number | null | undefined) {
  if (sec == null) return '-'
  if (sec < 60) return `${sec}초`
  if (sec < 3600) return `${Math.floor(sec / 60)}분${sec % 60 ? ` ${sec % 60}초` : ''}`
  return `${Math.floor(sec / 3600)}시간${Math.floor((sec % 3600) / 60) ? ` ${Math.floor((sec % 3600) / 60)}분` : ''}`
}
const hms = (t: string) => t.slice(11, 19)
const mdhm = (t: string) => `${t.slice(5, 7)}/${t.slice(8, 10)} ${t.slice(11, 16)}`

function stepText(s: Step) {
  switch (s.action) {
    case 'SEARCH': return s.query ? `“${s.query}”` : '전체 상품'
    case 'PRODUCT': return s.productName ?? s.productCode ?? ''
    case 'CART_ADD':
    case 'CART_REMOVE': return `${s.productName ?? s.skuCode ?? ''}${s.option ? ` (${s.option})` : ''}`
    default: return ''
  }
}

export default function AdminAgentActivity() {
  const [days, setDays] = useState(7)
  const [client, setClient] = useState('')
  const [data, setData] = useState<Activity | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    getJson<Activity>(`/api/admin/agents/activity?days=${days}${client ? `&client=${encodeURIComponent(client)}` : ''}`)
      .then((x) => { setData(x); setError(null) }, (e) => setError(e instanceof ApiError ? e.problems.join(' / ') : '불러오지 못했어요'))
  }, [days, client])

  const s = data?.summary
  const maxViews = Math.max(1, ...(data?.products ?? []).map((p) => p.views))
  const actionTotal = (data?.actions ?? []).reduce((a, r) => a + r.count, 0)

  return (
    <div className="agent-stats">
      <div className="dash-bar">
        <div className="seg" role="tablist" aria-label="기간">
          {RANGES.map((r) => (
            <button key={r.days} type="button" role="tab" aria-selected={days === r.days} className={days === r.days ? 'on' : ''} onClick={() => setDays(r.days)}>{r.label}</button>
          ))}
        </div>
        <label className="agent-filter">
          에이전트{' '}
          <select value={client} onChange={(e) => setClient(e.target.value)}>
            <option value="">전체</option>
            {(data?.clients ?? []).map((c) => <option key={c.code} value={c.code}>{c.name} ({c.code})</option>)}
          </select>
        </label>
        {data && <span className="admin-muted">{data.from} ~ {data.to}</span>}
      </div>
      {error && <p className="form-error">{error}</p>}
      {data && data.demoRows > 0 && (
        <p className="agent-demo-note">이 기간 기록 {n(s?.requests ?? 0)}건 중 {n(data.demoRows)}건은 <b>데모 데이터</b>예요. 데모 에이전트가 담은 기록에 맞춰 만든 것이고, 실제 API 요청은 지금부터 그대로 쌓여요.</p>
      )}
      {data?.truncated && <p className="form-error">기록이 너무 많아서 앞쪽 5만 건만 계산했어요. 기간을 줄이거나 에이전트를 골라 주세요.</p>}

      {s && (
        <div className="kpi-row">
          <div className="kpi">
            <span className="kpi-label">요청</span>
            <b className="kpi-value">{n(s.requests)}<small>건</small></b>
            <span className="kpi-since">평균 처리 {s.avgMs == null ? '-' : `${n(s.avgMs)}ms`}</span>
          </div>
          <div className="kpi">
            <span className="kpi-label">방문 <small>({data?.visitGapMin}분 넘게 쉬면 새 방문)</small></span>
            <b className="kpi-value">{n(s.visits)}<small>번</small></b>
            <span className="kpi-since">평균 방문 길이 {dur(s.avgVisitSec)}</span>
          </div>
          <div className="kpi">
            <span className="kpi-label">담기까지 간 방문</span>
            <b className="kpi-value">{rate(s.addVisits, s.visits)}</b>
            <span className="kpi-since">{n(s.addVisits)}번 / 방문 {n(s.visits)}번</span>
          </div>
          <div className="kpi">
            <span className="kpi-label">실패한 요청</span>
            <b className="kpi-value">{rate(s.failures, s.requests)}</b>
            <span className="kpi-since">{n(s.failures)}건 (키·토큰·없는 상품 등) · 담기 거절 {n(s.rejected)}건 별도</span>
          </div>
        </div>
      )}

      {data && (
        <>
          <div className="dash-grid agent-grid">
            <div className="todo-card">
              <h2>에이전트가 많이 본 상품 <small>머문 시간 = 상품을 본 뒤 다음 요청까지 · 최대 20개</small></h2>
              {data.products.length === 0 ? <p className="admin-muted">이 기간에 에이전트가 본 상품이 없어요.</p> : (
                <div className="table-wrap"><table className="top-table">
                  <thead><tr><th>순위</th><th>상품</th><th>본 횟수</th><th className="num">평균 머문 시간</th><th className="num">본 뒤 담김</th></tr></thead>
                  <tbody>
                    {data.products.map((p) => (
                      <tr key={p.productCode}>
                        <td className="rk">{p.rank}</td>
                        <td className="nm">{p.productName}<small>{p.productCode}</small></td>
                        <td className="bar-cell">
                          <span className="cell-bar"><i style={{ width: `${Math.max(4, Math.round((p.views / maxViews) * 100))}%` }} /></span>
                          <span className="amt">{n(p.views)}회</span>
                        </td>
                        <td className="num">{dur(p.avgStaySec)}</td>
                        <td className="num">{rate(p.addedAfter, p.views)} <small className="admin-muted">({n(p.addedAfter)}/{n(p.views)})</small></td>
                      </tr>
                    ))}
                  </tbody>
                </table></div>
              )}
            </div>
            <div className="todo-card">
              <h2>요청 종류 <small>합계 {n(actionTotal)}건</small></h2>
              <ul className="donut-legend">
                {data.actions.filter((a) => a.count > 0).map((a) => (
                  <li key={a.action}>
                    <span className="nm">{ACTION_LABEL[a.action] ?? a.action}</span>
                    <span className="pct">{rate(a.count, actionTotal)}</span>
                    <span className="amt">{n(a.count)}건{a.failures > 0 && <small className="bad"> · 실패 {n(a.failures)}</small>}</span>
                  </li>
                ))}
              </ul>
              <h2 className="agent-sub-h">많이 찾은 검색어</h2>
              {data.searches.length === 0 ? <p className="admin-muted">검색이 없어요.</p> : (
                <ul className="donut-legend">
                  {data.searches.map((q) => (
                    <li key={q.query}><span className="nm">{q.query}</span><span className="pct" /><span className="amt">{n(q.count)}번</span></li>
                  ))}
                </ul>
              )}
            </div>
          </div>

          <div className="todo-card">
            <h2>최근 방문 타임라인 <small>최근 30번 · 막대 길이 = 다음 요청까지 걸린 시간</small></h2>
            {data.visits.length === 0 ? <p className="admin-muted">이 기간에 에이전트 요청이 없어요.</p> : (
              <div className="visit-list">
                {data.visits.map((v, i) => {
                  const maxStay = Math.max(1, ...v.steps.map((x) => x.staySec ?? 0))
                  return (
                    <details key={`${v.clientCode}-${v.grantId}-${v.startedAt}`} className="visit" open={i === 0}>
                      <summary>
                        <span className="visit-time">{mdhm(v.startedAt)}</span>
                        <span className="visit-who">{v.serviceName ?? '키 없음·무효'} <small>{v.grantId != null ? `회원 연결 #${v.grantId}` : '토큰 없이'}</small></span>
                        <span className="visit-meta">요청 {n(v.requests)}개 · {dur(v.seconds)}</span>
                        <span className={`visit-tag ${v.added ? 'add' : ''}`}>{v.added ? '담기까지 감' : '둘러보기만'}</span>
                        {v.demo && <span className="visit-tag demo">데모</span>}
                      </summary>
                      <ol className="visit-steps">
                        {v.steps.map((st, j) => (
                          <li key={j} className={st.status >= 400 ? 'fail' : st.rejected ? 'rejected' : ''}>
                            <span className="st-time">{hms(st.at)}</span>
                            <span className={`st-act a-${st.action}`}>{ACTION_LABEL[st.action] ?? st.action}</span>
                            <span className="st-what">
                              {stepText(st)}
                              {st.status >= 400 && <b className="bad"> 실패 {st.status}</b>}
                              {st.rejected && <b className="bad"> 거절</b>}
                            </span>
                            <span className="st-stay">
                              {st.staySec != null && <>
                                <span className="cell-bar"><i style={{ width: `${Math.max(3, Math.round((st.staySec / maxStay) * 100))}%` }} /></span>
                                <span className="amt">{dur(st.staySec)}</span>
                              </>}
                              {st.staySec == null && <span className="admin-muted">마지막</span>}
                            </span>
                          </li>
                        ))}
                      </ol>
                      {v.requests > v.steps.length && <p className="admin-muted">요청이 많아서 앞쪽 {v.steps.length}개만 보여요.</p>}
                    </details>
                  )
                })}
              </div>
            )}
          </div>
          <p className="admin-muted">
            방문 = 같은 에이전트·같은 회원 연결의 요청이 {data.visitGapMin}분 넘게 끊기지 않고 이어진 묶음이에요. 토큰 없이 조회하면 회원을 알 수 없어서 따로 묶여요.
            "본 뒤 담김"은 상품을 본 뒤 {data.viewToAddMin}분 안에 같은 에이전트가 그 상품을 담은 경우예요(토큰과 함께 봤으면 같은 회원 연결만). 참고용이에요.
            고객 브라우저에는 아무것도 심지 않고, 서버가 받은 에이전트 요청만 적어요. 기록은 {data.keepDays}일 지나면 자동으로 지워져요.
          </p>
        </>
      )}
    </div>
  )
}
