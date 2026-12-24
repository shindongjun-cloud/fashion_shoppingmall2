import { useState } from 'react'
import { Link } from 'react-router'
import { ApiError } from '../api/auth'
import { findLoginId, resetPassword, sendResetCode } from '../api/account'
import DemoMailboxHint from '../components/DemoMailboxHint'

const errText = (e: unknown) => (e instanceof ApiError ? e.problems.join(' / ') : '처리하지 못했어요')

// 아이디 찾기 (/find-id) · 비밀번호 재설정 (/password-reset): 가입 이메일로 확인해요. 소셜 로그인 계정은 해당 서비스에서 찾아요
export default function FindAccountPage({ mode }: { mode: 'id' | 'password' }) {
  return (
    <div className="auth-box">
      <h1>{mode === 'id' ? '아이디 찾기' : '비밀번호 재설정'}</h1>
      <p className="auth-alt">
        <Link to="/find-id">아이디 찾기</Link> · <Link to="/password-reset">비밀번호 재설정</Link> · <Link to="/login">로그인</Link>
      </p>
      {mode === 'id' ? <FindId key="id" /> : <Reset key="pw" />}
    </div>
  )
}

function FindId() {
  const [name, setName] = useState(''); const [email, setEmail] = useState('')
  const [sent, setSent] = useState(false); const [err, setErr] = useState<string | null>(null); const [busy, setBusy] = useState(false)
  // 맞든 틀리든 같은 안내예요: 화면에 "찾았다/못 찾았다"를 보여 주면 남의 이메일이 가입됐는지 알 수 있어요 (2026-12-24 보안 점검)
  return (
    <form onSubmit={(e) => {
      e.preventDefault(); setBusy(true); setErr(null); setSent(false)
      findLoginId(name.trim(), email.trim()).then(() => setSent(true), (e2) => setErr(errText(e2))).finally(() => setBusy(false))
    }}>
      <label className="field">이름<input value={name} autoComplete="name" onChange={(e) => setName(e.target.value)} /></label>
      <label className="field">가입한 이메일<input type="email" value={email} autoComplete="email" onChange={(e) => setEmail(e.target.value)} /></label>
      {err && <p className="form-error">{err}</p>}
      {sent && <p className="welcome">입력한 이름·이메일로 가입한 아이디가 있으면, 그 이메일로 아이디(일부 가림)를 보냈어요. <Link to="/login">로그인</Link></p>}
      {sent && <DemoMailboxHint what="메일" />}
      <button type="submit" className="btn-main" disabled={busy || !name.trim() || !email.trim()}>찾기</button>
    </form>
  )
}

function Reset() {
  const [loginId, setLoginId] = useState(''); const [email, setEmail] = useState('')
  const [sent, setSent] = useState(false)
  const [code, setCode] = useState(''); const [pw, setPw] = useState(''); const [pw2, setPw2] = useState('')
  const [err, setErr] = useState<string | null>(null); const [done, setDone] = useState(false); const [busy, setBusy] = useState(false)
  const run = (p: Promise<unknown>) => { setBusy(true); setErr(null); p.catch((e) => setErr(errText(e))).finally(() => setBusy(false)) }
  if (done) return <p className="welcome">비밀번호를 바꿨어요. 모든 기기에서 로그아웃됐고, 잠겨 있었다면 풀렸어요. <Link to="/login">로그인</Link></p>
  return (
    <form onSubmit={(e) => e.preventDefault()}>
      <label className="field">아이디<input value={loginId} autoComplete="username" disabled={sent} onChange={(e) => setLoginId(e.target.value)} /></label>
      <label className="field">가입한 이메일<input type="email" value={email} autoComplete="email" disabled={sent} onChange={(e) => setEmail(e.target.value)} /></label>
      {!sent ? (
        <button type="button" className="btn-main" disabled={busy || !loginId.trim() || !email.trim()} onClick={() => run(
          sendResetCode(loginId.trim(), email.trim()).then(() => setSent(true)))}>확인 코드 받기</button>
      ) : (<>
        <p className="hint">아이디와 이메일이 맞으면 확인 코드를 메일로 보냈어요 (10분 안에 입력, 1분 안에 다시 눌러도 새로 보내지 않아요).</p>
        <DemoMailboxHint what="확인 코드" />
        <label className="field">확인 코드 6자리<input value={code} inputMode="numeric" maxLength={6} onChange={(e) => setCode(e.target.value)} /></label>
        <label className="field">새 비밀번호 (영문·숫자 포함 8~20자)<input type="password" value={pw} autoComplete="new-password" onChange={(e) => setPw(e.target.value)} /></label>
        <label className="field">새 비밀번호 확인<input type="password" value={pw2} autoComplete="new-password" onChange={(e) => setPw2(e.target.value)} /></label>
        {pw2 && pw !== pw2 && <p className="form-error">새 비밀번호가 서로 달라요</p>}
        <button type="button" className="btn-main" disabled={busy || code.length !== 6 || !pw || pw !== pw2} onClick={() => run(
          resetPassword(loginId.trim(), email.trim(), code, pw).then(() => setDone(true)))}>비밀번호 바꾸기</button>
        <button type="button" className="btn-link" onClick={() => { setSent(false); setCode('') }}>처음부터</button>
      </>)}
      {err && <p className="form-error">{err}</p>}
    </form>
  )
}
