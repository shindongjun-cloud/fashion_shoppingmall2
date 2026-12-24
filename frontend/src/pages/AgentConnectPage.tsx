import { useEffect, useState } from 'react'
import { Navigate, useSearchParams } from 'react-router'
import { useAuth } from '../auth/AuthContext'
import { ApiError } from '../api/auth'
import { connectAgent, fetchConnectInfo, type ConnectInfo } from '../api/account'

// AI 에이전트 연결 동의: /agent/connect?client=AGT-0001&level=EDIT_CART&redirect_uri=https://…&state=…
// 동의하면 에이전트 주소로 돌아가요(갱신 토큰을 붙여서). 거절하면 error=access_denied
export default function AgentConnectPage() {
  const { me } = useAuth()
  const [params] = useSearchParams()
  const client = params.get('client') ?? ''
  const level = params.get('level')
  const redirectUri = params.get('redirect_uri')
  const state = params.get('state')
  const [info, setInfo] = useState<ConnectInfo | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [days, setDays] = useState(90)
  const [limit, setLimit] = useState(30)
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    if (!me || !client) return
    fetchConnectInfo(client, level, redirectUri).then(setInfo, (e) => setErr(e instanceof ApiError ? e.problems.join(' / ') : '불러오지 못했어요'))
  }, [me, client, level, redirectUri])

  if (me === undefined) return <p className="empty">확인 중…</p>
  if (me === null) return <Navigate to={`/login?next=${encodeURIComponent(`/agent/connect?${params}`)}`} replace />
  if (!client) return <p className="empty">에이전트 정보가 없어요.</p>
  if (err) return <div className="auth-box"><h1>에이전트 연결</h1><p className="form-error">{err}</p></div>
  if (!info) return <p className="empty">불러오는 중…</p>

  const deny = () => {
    const sep = info.redirectUri.includes('?') ? '&' : '?'
    window.location.href = `${info.redirectUri}${sep}error=access_denied${state ? `&state=${encodeURIComponent(state)}` : ''}`
  }
  return (
    <div className="auth-box wide">
      <h1>AI 에이전트 연결</h1>
      <p><b>{info.serviceName}</b> ({info.operatorName})가 내 계정에 접근하려고 해요.</p>
      <table className="info"><tbody>
        <tr><th>맡기는 일</th><td>{info.levelName}</td></tr>
        <tr><th>내용</th><td>{info.consentText}</td></tr>
        <tr><th>기간</th><td>
          <select value={days} onChange={(e) => setDays(Number(e.target.value))}>
            {[30, 90, 180, 365].map((d) => <option key={d} value={d}>{d}일</option>)}
          </select></td></tr>
        {info.level === 'EDIT_CART' && <tr><th>하루 담기 횟수</th><td>
          <select value={limit} onChange={(e) => setLimit(Number(e.target.value))}>
            {[5, 10, 20, 30].map((n) => <option key={n} value={n}>{n}회</option>)}
          </select></td></tr>}
      </tbody></table>
      <p className="hint small">주문·결제는 맡길 수 없어요. 내 정보 → "연결한 AI 에이전트"에서 언제든 철회할 수 있어요.</p>
      <div className="row-buttons">
        <button type="button" className="btn-main" disabled={busy} onClick={() => {
          setBusy(true)
          connectAgent(client, { consentTicket: info.consentTicket, level: info.level, days, dailyLimit: limit, state })
            .then((r) => { window.location.href = r.redirectTo }, (e) => { setErr(e instanceof ApiError ? e.problems.join(' / ') : '연결하지 못했어요'); setBusy(false) })
        }}>동의하고 연결</button>
        <button type="button" className="btn-sub" onClick={deny}>거절</button>
      </div>
    </div>
  )
}
