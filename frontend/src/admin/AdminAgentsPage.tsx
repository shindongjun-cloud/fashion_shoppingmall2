import { useCallback, useEffect, useState } from 'react'
import { ApiError, postJson } from '../api/auth'
import { getJson } from '../api/admin'
import { AGENT_LEVEL_LABEL } from '../api/account'
import { useSearchParams } from 'react-router'
import AdminAgentCartStats from './AdminAgentCartStats'
import AdminAgentActivity from './AdminAgentActivity'

type ClientRow = {
  clientCode: string; serviceName: string; operatorName: string; operatorEmail: string; redirectUri: string; tier: string; allowedLevel: string
  status: string; suspendReason: string | null; approvedAt: string | null; keyPrefix: string | null; keyExpiresAt: string | null
  rotatingKeys: number; activeGrants: number; agentCartLines: number
}
type IssuedKey = { apiKey: string; keyPrefix: string; expiresAt: string; oldKeyGraceUntil: string | null }
const STATUS: Record<string, string> = { APPLIED: '신청', APPROVED: '승인', SUSPENDED: '정지', TERMINATED: '해지' }
const errText = (e: unknown) => (e instanceof ApiError ? e.problems.join(' / ') : '처리하지 못했어요')

// AI 에이전트 관리 (최고 관리자): 등록 → 승인(이용 약관) → API 키 발급·교체 → 허용 단계 · 정지 · 재개 · 해지
// 탭: 관리 / 장바구니 통계(?tab=stats) / 요청 기록(?tab=log)
export default function AdminAgentsPage() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'stats' ? 'stats' : params.get('tab') === 'log' ? 'log' : 'manage'
  const [rows, setRows] = useState<ClientRow[] | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [key, setKey] = useState<(IssuedKey & { code: string }) | null>(null)
  const [busy, setBusy] = useState(false)
  const [form, setForm] = useState({ serviceName: '', operatorName: '', operatorEmail: '', redirectUri: 'https://', allowedLevel: 'EDIT_CART', tier: 'BASIC' })
  const load = useCallback(() => getJson<ClientRow[]>('/api/admin/agents').then(setRows, (e) => setMsg({ ok: false, text: errText(e) })), [])
  useEffect(() => { load() }, [load])
  const run = (p: () => Promise<string>) => {
    setBusy(true); setMsg(null)
    p().then((t) => { setMsg({ ok: true, text: t }); return load() }, (e) => setMsg({ ok: false, text: errText(e) })).finally(() => setBusy(false))
  }
  const ask = (label: string) => { const r = prompt(label); return r && r.trim() ? r.trim() : null }

  return (
    <section>
      <h1 className="admin-title">AI 에이전트</h1>
      <div className="seg agent-tabs" role="tablist" aria-label="AI 에이전트 화면">
        <button type="button" role="tab" aria-selected={tab === 'manage'} className={tab === 'manage' ? 'on' : ''} onClick={() => setParams({})}>에이전트 관리</button>
        <button type="button" role="tab" aria-selected={tab === 'stats'} className={tab === 'stats' ? 'on' : ''} onClick={() => setParams({ tab: 'stats' })}>장바구니 통계</button>
        <button type="button" role="tab" aria-selected={tab === 'log'} className={tab === 'log' ? 'on' : ''} onClick={() => setParams({ tab: 'log' })}>요청 기록</button>
      </div>
      {tab === 'stats' ? <AdminAgentCartStats /> : tab === 'log' ? <AdminAgentActivity /> : <>
      <p className="admin-muted">에이전트는 상품 조회 · 장바구니 보기 · 장바구니 담기·빼기만 할 수 있어요(주문·결제 불가). 회원이 연결 화면에서 동의해야 장바구니에 접근해요.</p>
      {msg && <p className={msg.ok ? 'welcome' : 'form-error'}>{msg.text}</p>}
      {key && (
        <div className="claim-panel">
          <p><b>{key.code}</b> 새 API 키 — <b>지금 한 번만</b> 보여 줘요. 운영사에 안전한 경로로 전달하세요.</p>
          <code className="api-key">{key.apiKey}</code>
          <p className="hint small">{key.expiresAt.slice(0, 10)}까지 유효{key.oldKeyGraceUntil && ` · 쓰던 키는 ${key.oldKeyGraceUntil} 동안 함께 쓸 수 있어요`}</p>
          <button type="button" className="btn-sub" onClick={() => { navigator.clipboard?.writeText(key.apiKey); }}>복사</button>{' '}
          <button type="button" className="btn-sub" onClick={() => setKey(null)}>닫기</button>
        </div>
      )}

      <h2>에이전트 등록</h2>
      <div className="inventory-bar">
        <input placeholder="서비스 이름" value={form.serviceName} onChange={(e) => setForm({ ...form, serviceName: e.target.value })} />
        <input placeholder="운영사" value={form.operatorName} onChange={(e) => setForm({ ...form, operatorName: e.target.value })} />
        <input placeholder="운영사 연락 이메일" value={form.operatorEmail} onChange={(e) => setForm({ ...form, operatorEmail: e.target.value })} />
        <input placeholder="돌아갈 주소 https://" value={form.redirectUri} onChange={(e) => setForm({ ...form, redirectUri: e.target.value })} />
        <select value={form.allowedLevel} onChange={(e) => setForm({ ...form, allowedLevel: e.target.value })} aria-label="허용 단계">
          {Object.entries(AGENT_LEVEL_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
        </select>
        <select value={form.tier} onChange={(e) => setForm({ ...form, tier: e.target.value })} aria-label="속도 등급">
          <option value="BASIC">기본</option><option value="PARTNER">파트너</option>
        </select>
        <button type="button" className="btn-main" disabled={busy} onClick={() => run(async () => {
          const r = await postJson<{ clientCode: string }>('/api/admin/agents', form)
          setForm({ ...form, serviceName: '', operatorName: '', operatorEmail: '', redirectUri: 'https://' })
          return `${r.clientCode}로 등록했어요(신청 상태). 승인해야 키를 발급할 수 있어요`
        })}>등록</button>
      </div>

      {rows && rows.length === 0 && <p className="admin-muted">등록한 에이전트가 없어요.</p>}
      {rows && rows.length > 0 && (
        <div className="table-wrap">
          <table className="admin-table">
            <thead><tr><th>코드</th><th>서비스 · 운영사</th><th>상태</th><th>허용 단계</th><th>API 키</th><th>연결 회원</th><th>처리</th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.clientCode}>
                  <td>{r.clientCode}<br /><small>{r.tier === 'PARTNER' ? '파트너' : '기본'}</small></td>
                  <td>{r.serviceName}<br /><small>{r.operatorName} · {r.operatorEmail}</small><br /><small>{r.redirectUri}</small></td>
                  <td>{STATUS[r.status] ?? r.status}{r.suspendReason && <><br /><small>{r.suspendReason}</small></>}</td>
                  <td>
                    <select value={r.allowedLevel} disabled={busy || r.status === 'TERMINATED'} aria-label="허용 단계" onChange={(e) => {
                      const lv = e.target.value
                      if (confirm(`허용 단계를 "${AGENT_LEVEL_LABEL[lv]}"로 바꿀까요? 낮추면 회원 연결도 함께 낮아지거나 철회돼요`))
                        run(async () => { await postJson(`/api/admin/agents/${r.clientCode}/level`, { level: lv }); return '허용 단계를 바꿨어요' })
                    }}>{Object.entries(AGENT_LEVEL_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select>
                  </td>
                  <td>{r.keyPrefix ? <>{r.keyPrefix}…<br /><small>{r.keyExpiresAt?.slice(0, 10)}까지{r.rotatingKeys > 0 && ' · 교체 유예 키 있음'}</small></> : '없음'}</td>
                  <td>{r.activeGrants}명<br /><small>담은 줄 {r.agentCartLines}</small></td>
                  <td className="row-buttons">
                    {r.status === 'APPLIED' && <button type="button" className="btn-sub" disabled={busy} onClick={() => {
                      if (confirm('운영사가 AI 에이전트 이용 약관에 동의했나요? 승인하면 지금 약관 버전이 기록돼요'))
                        run(async () => { await postJson(`/api/admin/agents/${r.clientCode}/approve`, {}); return '승인했어요' })
                    }}>승인</button>}
                    {r.status === 'APPROVED' && <button type="button" className="btn-sub" disabled={busy} onClick={() => {
                      if (!r.keyPrefix || confirm('새 키를 발급할까요? 쓰던 키는 7일 동안 함께 쓸 수 있어요'))
                        run(async () => { const k = await postJson<IssuedKey>(`/api/admin/agents/${r.clientCode}/keys`, {}); setKey({ ...k, code: r.clientCode }); return '키를 발급했어요' })
                    }}>{r.keyPrefix ? '키 교체' : '키 발급'}</button>}
                    {r.keyPrefix && <button type="button" className="btn-sub" disabled={busy} onClick={() => {
                      const reason = ask('키를 모두 무효로 할 사유 (유출 의심 등)'); if (reason) run(async () => { await postJson(`/api/admin/agents/${r.clientCode}/keys/revoke`, { reason }); return '키를 모두 무효로 했어요' })
                    }}>키 무효</button>}
                    {r.status === 'APPROVED' && <button type="button" className="btn-sub" disabled={busy} onClick={() => {
                      const reason = ask('정지 사유'); if (reason) run(async () => { await postJson(`/api/admin/agents/${r.clientCode}/status`, { action: 'SUSPEND', reason }); return '정지했어요(회원 연결 일시 정지)' })
                    }}>정지</button>}
                    {r.status === 'SUSPENDED' && <button type="button" className="btn-sub" disabled={busy} onClick={() =>
                      run(async () => { await postJson(`/api/admin/agents/${r.clientCode}/status`, { action: 'RESUME' }); return '다시 열었어요' })}>재개</button>}
                    {r.status !== 'TERMINATED' && <button type="button" className="btn-sub" disabled={busy} onClick={() => {
                      const reason = ask('해지 사유 (되돌릴 수 없어요)'); if (reason) run(async () => { await postJson(`/api/admin/agents/${r.clientCode}/status`, { action: 'TERMINATE', reason }); return '해지했어요' })
                    }}>해지</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <h2>에이전트 개발자 안내</h2>
      <pre className="api-doc">{`연결: 회원을 /agent/connect?client=AGT-0001&level=EDIT_CART&redirect_uri=<등록 주소>&state=<임의값> 으로 보내요
     → 동의하면 redirect_uri?code=ac_…&state=… 로 돌아가요 (1회용 연결 코드, 5분)
코드 교환: POST /api/agent/token  (X-Agent-Key)  {"code":"ac_…"} → refreshToken + accessToken (갱신 토큰은 이때 한 번만 받아요)
토큰: POST /api/agent/token  (X-Agent-Key)  {"refreshToken":"rt_…"} → accessToken(1시간)
상품: GET  /api/agent/products?q=&category=&page=   GET /api/agent/products/{코드}  (키 없으면 분당 30회)
장바구니: GET /api/agent/cart · POST /api/agent/cart/items {"skuCode","quantity"≤5} · POST /api/agent/cart/remove {"skuCode"}
        (X-Agent-Key + Authorization: Bearer <accessToken>)
기록: 모든 요청은 요청 기록(30일 보관)에 남아요. 상품 조회에도 Authorization을 같이 보내면 회원별 방문으로 묶여요(조회에는 필수 아님)`}</pre>
      </>}
    </section>
  )
}
