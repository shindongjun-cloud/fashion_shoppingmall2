import { useEffect, useState, type ReactNode } from 'react'
import { Link, Navigate } from 'react-router'
import { useAuth } from '../auth/AuthContext'
import { ApiError } from '../api/auth'
import { connectAgent, fetchMyAgents, revokeAgent } from '../api/account'
import {
  demoAdd, demoCart, demoProduct, demoReceive, demoRemove, demoReset, demoSearch, demoToken, fetchDemoStatus, parseBody,
  type DemoStatus, type Exchange,
} from '../api/agentDemo'

// AI 에이전트 체험 (데모 전용): 버튼을 누르면 서버 안의 가짜 에이전트가 공개 에이전트 API를 진짜로 불러요.
// 단계마다 주고받은 요청·응답을 그대로 보여 줘요. 나중에 Claude API를 붙이면 맨 아래 "말로 시키기"가 같은 도구를 써요

type Card = { productCode: string; productName: string; price: number; imageUrl: string | null; soldOut: boolean }
type Detail = { productCode: string; productName: string; colors: { name: string; sizes: { sizeName: string; skuCode: string; soldOut: boolean }[] }[] }

const errText = (e: unknown) => (e instanceof ApiError ? e.problems.join(' / ') : '요청하지 못했어요')

export default function AgentDemoPage() {
  const { me } = useAuth()
  const [status, setStatus] = useState<DemoStatus | null>(null)
  const [off, setOff] = useState<string | null>(null)
  const [log, setLog] = useState<Record<string, Exchange>>({})
  const [err, setErr] = useState<Record<string, string>>({})
  const [busy, setBusy] = useState<string | null>(null)
  const [limit, setLimit] = useState(10)
  const [query, setQuery] = useState('Coat')
  const [detail, setDetail] = useState<Detail | null>(null)
  const [skuCode, setSkuCode] = useState('')
  const [qty, setQty] = useState(1)
  const [revoked, setRevoked] = useState(false)

  useEffect(() => {
    if (!me) return
    fetchDemoStatus().then(setStatus, (e) => setOff(errText(e)))
  }, [me])

  if (me === undefined) return <p className="empty">확인 중…</p>
  if (me === null) return <Navigate to={`/login?next=${encodeURIComponent('/agent/demo')}`} replace />
  if (off) return <div className="auth-box"><h1>AI 에이전트 체험</h1><p className="hint">데모 모드에서만 열리는 화면이에요. ({off})</p></div>
  if (!status) return <p className="empty">불러오는 중…</p>

  /** 단계 실행: 결과 요청·응답을 그 단계에 기록 */
  const step = async (key: string, f: () => Promise<Exchange | void>) => {
    setBusy(key)
    setErr((m) => ({ ...m, [key]: '' }))
    try {
      const ex = await f()
      if (ex) setLog((l) => ({ ...l, [key]: ex }))
    } catch (e) {
      setErr((m) => ({ ...m, [key]: errText(e) }))
    } finally {
      setBusy(null)
    }
  }

  const connect = () => step('connect', async () => {
    const r = await connectAgent(status.clientCode, { level: 'EDIT_CART', days: 30, dailyLimit: limit, state: 'demo' })
    setStatus(await demoReceive(r.redirectTo))
    setRevoked(false)
    setLog({})
  })
  const token = () => step('token', async () => {
    const ex = await demoToken()
    setStatus(await fetchDemoStatus())
    return ex
  })
  const search = () => step('search', async () => {
    setDetail(null)
    setSkuCode('')
    return demoSearch(query)
  })
  const pick = (code: string) => step('detail', async () => {
    const ex = await demoProduct(code)
    const d = parseBody<Detail>(ex)
    setDetail(d)
    const first = d?.colors.flatMap((c) => c.sizes).find((s) => !s.soldOut)
    setSkuCode(first?.skuCode ?? '')
    return ex
  })
  const revoke = () => step('revoke', async () => {
    const mine = await fetchMyAgents()
    const g = mine.find((x) => x.serviceName === status.serviceName && (x.status === 'ACTIVE' || x.status === 'PAUSED'))
    if (!g) throw new ApiError(['철회할 연결이 없어요. ① 연결부터 해 주세요'])
    await revokeAgent(g.grantId)
    setRevoked(true)
  })
  const restart = () => step('connect', async () => {
    await demoReset()
    setStatus(await fetchDemoStatus())
    setLog({})
    setDetail(null)
    setRevoked(false)
  })

  const cards = parseBody<{ items: Card[] }>(log.search)?.items ?? []
  const can = { token: status.connected, act: status.hasAccessToken }

  return (
    <div className="agent-demo">
      <h1>AI 에이전트 체험</h1>
      <p className="hint">
        <b>{status.serviceName}</b>가 내 계정에 연결해 상품을 찾고 장바구니에 담는 과정을 단계별로 눌러 봐요.
        버튼을 누르면 서버 안의 데모 에이전트가 <b>실제 공개 에이전트 API</b>(<code>/api/agent/…</code>)를 API 키({status.keyPrefix})로 불러요.
        아래 상자에 오간 요청·응답이 그대로 보여요(키·토큰은 앞부분만).
      </p>

      <Step n="①" title="연결 동의" desc="회원이 에이전트에 '장바구니 담기·빼기'를 맡겨요. 주문·결제는 맡길 수 없어요." done={status.connected && !revoked}
        error={err.connect}>
        <label className="inline">하루 담기 횟수 <select value={limit} onChange={(e) => setLimit(Number(e.target.value))}>
          {[5, 10, 20, 30].map((n) => <option key={n} value={n}>{n}회</option>)}</select></label>
        <button type="button" className="btn-main" disabled={!!busy} onClick={connect}>동의하고 연결</button>
        <p className="hint small">실제 서비스에서는 동의 화면(<Link to={`/agent/connect?client=${status.clientCode}&level=EDIT_CART`}>/agent/connect</Link>) 뒤
          브라우저가 에이전트 주소({status.redirectUri})로 넘어가며 갱신 토큰을 전해요. 체험에서는 이 화면이 그 주소를 데모 에이전트에게 넘겨줘요.</p>
      </Step>

      <Step n="②" title="접근 토큰 받기" desc="에이전트가 갱신 토큰 + API 키로 1시간짜리 접근 토큰을 받아요." done={status.hasAccessToken && !revoked}
        error={err.token} ex={log.token}>
        <button type="button" className="btn-main" disabled={!!busy || !can.token} onClick={token}>토큰 받기</button>
      </Step>

      <Step n="③" title="상품 검색" desc="상품 조회는 키만 있으면 돼요(회원 정보 없음)." error={err.search || err.detail} ex={log.detail ?? log.search}>
        <input value={query} onChange={(e) => setQuery(e.target.value)} placeholder="상품 이름 (예: Coat, Knit)" aria-label="검색어" />
        <button type="button" className="btn-main" disabled={!!busy} onClick={search}>검색</button>
        {cards.length > 0 && (
          <ul className="agent-demo-cards">
            {cards.slice(0, 8).map((c) => (
              <li key={c.productCode}>
                <button type="button" className={detail?.productCode === c.productCode ? 'on' : ''} disabled={!!busy} onClick={() => pick(c.productCode)}>
                  {c.imageUrl && <img src={c.imageUrl} alt="" />}
                  <span>{c.productName}</span>
                  <small>{c.price.toLocaleString()}원{c.soldOut ? ' · 품절' : ''}</small>
                </button>
              </li>
            ))}
          </ul>
        )}
        {log.search && cards.length === 0 && <p className="hint small">검색 결과가 없어요. 다른 단어로 찾아 봐요.</p>}
      </Step>

      <Step n="④" title="장바구니 담기" desc="한 번에 1~5개, 하루 횟수 안에서만 담아요. 6개를 넣으면 거절되는 것도 확인해 봐요."
        error={err.add} ex={log.add}>
        {detail ? (
          <>
            <select value={skuCode} onChange={(e) => setSkuCode(e.target.value)} aria-label="옵션">
              {detail.colors.flatMap((c) => c.sizes.map((s) => (
                <option key={s.skuCode} value={s.skuCode} disabled={s.soldOut}>{c.name} / {s.sizeName}{s.soldOut ? ' (품절)' : ''}</option>
              )))}
            </select>
            <select value={qty} onChange={(e) => setQty(Number(e.target.value))} aria-label="수량">
              {[1, 2, 3, 4, 5, 6].map((n) => <option key={n} value={n}>{n}개{n === 6 ? ' (한도 초과)' : ''}</option>)}
            </select>
            <button type="button" className="btn-main" disabled={!!busy || !can.act || !skuCode} onClick={() => step('add', () => demoAdd(skuCode, qty))}>담기</button>
          </>
        ) : <p className="hint small">③에서 상품을 하나 골라 주세요.</p>}
      </Step>

      <Step n="⑤" title="장바구니 보기 · 빼기" desc="에이전트는 자기가 담은 줄만 뺄 수 있어요. 내 장바구니에서는 '○○ 에이전트가 담음'으로 보여요."
        error={err.cart} ex={log.cart}>
        <button type="button" className="btn-sub" disabled={!!busy || !can.act} onClick={() => step('cart', demoCart)}>에이전트가 장바구니 보기</button>
        <button type="button" className="btn-sub" disabled={!!busy || !can.act || !skuCode} onClick={() => step('cart', () => demoRemove(skuCode))}>고른 옵션 빼기</button>
        <Link to="/cart" className="small-link">내 장바구니에서 확인 →</Link>
      </Step>

      <Step n="⑥" title="연결 철회 → 막히는지 확인" desc="회원이 철회하면 에이전트가 이미 받은 토큰도 바로 거부돼요(401)." done={revoked}
        error={err.revoke || err.after} ex={log.after}>
        <button type="button" className="btn-sub" disabled={!!busy || !status.connected || revoked} onClick={revoke}>연결 철회</button>
        <button type="button" className="btn-sub" disabled={!!busy || !revoked} onClick={() => step('after', demoCart)}>철회 뒤 장바구니 보기 시도</button>
        <button type="button" className="btn-link" disabled={!!busy} onClick={restart}>처음부터 다시</button>
      </Step>

      <section className="agent-demo-step disabled">
        <h2>말로 시키기 <small>(준비 중)</small></h2>
        <p className="hint small">Claude API를 연결하면 "검정 코트 M 사이즈 하나 담아 줘"처럼 말로 시키고, AI가 위의 도구(검색·장바구니 보기·담기·빼기)를 직접 골라 불러요.
          지금은 API 키가 없어 꺼져 있어요.</p>
        <input disabled placeholder="예: 겨울에 입을 코트 하나 장바구니에 담아 줘" aria-label="말로 시키기" />
      </section>
    </div>
  )
}

function Step({ n, title, desc, done, error, ex, children }: {
  n: string; title: string; desc: string; done?: boolean; error?: string; ex?: Exchange; children: ReactNode
}) {
  return (
    <section className={`agent-demo-step${done ? ' done' : ''}`}>
      <h2>{n} {title}{done && <small> 완료</small>}</h2>
      <p className="hint small">{desc}</p>
      <div className="agent-demo-actions">{children}</div>
      {error && <p className="form-error">{error}</p>}
      {ex && <ExchangeBox ex={ex} />}
    </section>
  )
}

function ExchangeBox({ ex }: { ex: Exchange }) {
  let body = ex.responseBody
  try { body = JSON.stringify(JSON.parse(ex.responseBody), null, 2) } catch { /* JSON이 아니면 그대로 */ }
  if (body.length > 4000) body = body.slice(0, 4000) + '\n… (길어서 줄였어요)'
  const ok = ex.status >= 200 && ex.status < 300
  return (
    <details className="agent-demo-ex" open>
      <summary><code>{ex.method} {ex.path}</code> <span className={ok ? 'ok' : 'bad'}>{ex.status}</span></summary>
      <pre>{Object.entries(ex.requestHeaders).map(([k, v]) => `${k}: ${v}`).join('\n')}{ex.requestBody ? `\n\n${ex.requestBody}` : ''}</pre>
      <pre>{body}</pre>
    </details>
  )
}
