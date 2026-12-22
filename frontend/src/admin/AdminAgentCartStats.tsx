import { useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import { getJson } from '../api/admin'

// AI 에이전트 장바구니 통계 (최고 관리자): 에이전트가 무엇을 담았는지, 고객이 뺐는지, 결국 샀는지, 왜 거절됐는지
// 에이전트 장바구니 변경 기록만 읽어요. 회원 개인정보는 받지 않아요(회원 수만)
type Summary = { adds: number; addedQty: number; rejected: number; customerRemoved: number; bought: number; members: number; agents: number }
type AgentRow = { clientCode: string; serviceName: string; status: string; adds: number; addedQty: number; rejected: number; customerRemoved: number; bought: number; members: number }
type ProductRow = { rank: number; productCode: string; productName: string; option: string; adds: number; addedQty: number; agents: number; customerRemoved: number; bought: number }
type CartStats = { from: string; to: string; buyDays: number; summary: Summary; agents: AgentRow[]; products: ProductRow[]; reasons: { reason: string; count: number }[] }

const STATUS: Record<string, string> = { APPLIED: '신청', APPROVED: '승인', SUSPENDED: '정지', TERMINATED: '해지' }
const RANGES = [{ days: 7, label: '최근 7일' }, { days: 30, label: '최근 30일' }, { days: 90, label: '최근 90일' }]
const ymd = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
const n = (v: number) => v.toLocaleString('ko-KR')
/** 비율: 분모가 0이면 "-" */
const rate = (a: number, b: number) => (b === 0 ? '-' : `${Math.round((a / b) * 100)}%`)

export default function AdminAgentCartStats() {
  const [days, setDays] = useState(30)
  const [data, setData] = useState<CartStats | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    const to = new Date()
    const from = new Date(to.getFullYear(), to.getMonth(), to.getDate() - (days - 1))
    getJson<CartStats>(`/api/admin/agents/cart-stats?from=${ymd(from)}&to=${ymd(to)}`)
      .then((x) => { setData(x); setError(null) }, (e) => setError(e instanceof ApiError ? e.problems.join(' / ') : '불러오지 못했어요'))
  }, [days])

  const s = data?.summary
  const maxAdds = Math.max(1, ...(data?.products ?? []).map((p) => p.adds))
  const rejectedTotal = (data?.reasons ?? []).reduce((a, r) => a + r.count, 0)

  return (
    <div className="agent-stats">
      <div className="dash-bar">
        <div className="seg" role="tablist" aria-label="기간">
          {RANGES.map((r) => (
            <button key={r.days} type="button" role="tab" aria-selected={days === r.days} className={days === r.days ? 'on' : ''} onClick={() => setDays(r.days)}>{r.label}</button>
          ))}
        </div>
        {data && <span className="admin-muted">{data.from} ~ {data.to}</span>}
      </div>
      {error && <p className="form-error">{error}</p>}

      {s && (
        <div className="kpi-row">
          <div className="kpi">
            <span className="kpi-label">에이전트가 담은 횟수</span>
            <b className="kpi-value">{n(s.adds)}<small>회</small></b>
            <span className="kpi-since">상품 {n(s.addedQty)}개 · 회원 {n(s.members)}명 · 에이전트 {n(s.agents)}개</span>
          </div>
          <div className="kpi">
            <span className="kpi-label">구매로 이어짐 <small>(담은 뒤 {data?.buyDays}일 안 결제)</small></span>
            <b className="kpi-value">{rate(s.bought, s.adds)}</b>
            <span className="kpi-since">{n(s.bought)}회 / 담기 {n(s.adds)}회</span>
          </div>
          <div className="kpi">
            <span className="kpi-label">고객이 뺀 비율</span>
            <b className="kpi-value">{rate(s.customerRemoved, s.adds)}</b>
            <span className="kpi-since">{n(s.customerRemoved)}회 · 높으면 엉뚱한 상품을 담는다는 뜻이에요</span>
          </div>
          <div className="kpi">
            <span className="kpi-label">담기 거절</span>
            <b className="kpi-value">{n(s.rejected)}<small>회</small></b>
            <span className="kpi-since">한도·금지 규칙에 막힌 시도</span>
          </div>
        </div>
      )}

      {data && (
        <>
          <div className="todo-card">
            <h2>에이전트별 <small>담기 많은 순</small></h2>
            <div className="table-wrap">
              <table className="top-table">
                <thead><tr><th>에이전트</th><th>상태</th><th className="num">회원</th><th className="num">담기</th><th className="num">구매로 이어짐</th><th className="num">고객이 뺌</th><th className="num">거절</th></tr></thead>
                <tbody>
                  {data.agents.map((a) => (
                    <tr key={a.clientCode}>
                      <td className="nm">{a.serviceName}<small>{a.clientCode}</small></td>
                      <td>{STATUS[a.status] ?? a.status}</td>
                      <td className="num">{n(a.members)}명</td>
                      <td className="num">{n(a.adds)}회 <small className="admin-muted">({n(a.addedQty)}개)</small></td>
                      <td className="num">{rate(a.bought, a.adds)} <small className="admin-muted">({n(a.bought)})</small></td>
                      <td className="num">{rate(a.customerRemoved, a.adds)} <small className="admin-muted">({n(a.customerRemoved)})</small></td>
                      <td className="num">{n(a.rejected)}회</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>

          <div className="dash-grid agent-grid">
            <div className="todo-card">
              <h2>에이전트가 많이 담은 상품 <small>옵션(컬러 / 사이즈)별 · 최대 20개</small></h2>
              {data.products.length === 0 ? <p className="admin-muted">이 기간에 에이전트가 담은 상품이 없어요.</p> : (
                <div className="table-wrap"><table className="top-table">
                  <thead><tr><th>순위</th><th>상품</th><th>담기</th><th className="num">구매</th><th className="num">고객이 뺌</th></tr></thead>
                  <tbody>
                    {data.products.map((p) => (
                      <tr key={p.rank}>
                        <td className="rk">{p.rank}</td>
                        <td className="nm">{p.productName}<small>{p.option}</small></td>
                        <td className="bar-cell">
                          <span className="cell-bar"><i style={{ width: `${Math.max(4, Math.round((p.adds / maxAdds) * 100))}%` }} /></span>
                          <span className="amt">{n(p.adds)}회 · {n(p.addedQty)}개</span>
                        </td>
                        <td className="num">{n(p.bought)}</td>
                        <td className="num">{n(p.customerRemoved)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table></div>
              )}
            </div>
            <div className="todo-card">
              <h2>거절 사유 <small>합계 {n(rejectedTotal)}회</small></h2>
              {data.reasons.length === 0 ? <p className="admin-muted">거절된 담기가 없어요.</p> : (
                <ul className="donut-legend">
                  {data.reasons.map((r) => (
                    <li key={r.reason}>
                      <span className="nm">{r.reason}</span>
                      <span className="pct">{rate(r.count, rejectedTotal)}</span>
                      <span className="amt">{n(r.count)}회</span>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          </div>
          <p className="admin-muted">"구매로 이어짐"은 에이전트가 담은 뒤 {data.buyDays}일 안에 같은 회원이 같은 상품 옵션을 결제한 경우예요. 다른 경로로 샀어도 세기 때문에 참고용이에요.</p>
        </>
      )}
    </div>
  )
}
