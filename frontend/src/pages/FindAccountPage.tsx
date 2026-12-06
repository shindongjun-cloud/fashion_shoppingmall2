import { useState } from 'react'
import { Link } from 'react-router'
import { ApiError } from '../api/auth'
import { findLoginId, resetPassword, sendResetCode } from '../api/account'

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
  const [result, setResult] = useState<string | null>(null); const [err, setErr] = useState<string | null>(null); const [busy, setBusy] = useState(false)
  return (
    <form onSubmit={(e) => {
      e.preventDefault(); setBusy(true); setErr(null); setResult(null)
      findLoginId(name.trim(), email.trim())
        .then((r) => (r.found ? setResult(r.maskedLoginId) : setErr('입력한 이름·이메일로 가입한 아이디를 찾지 못했어요')), (e2) => setErr(errText(e2)))
        .finally(() => setBusy(false))
    }}>
      <label className="field">이름<input value={name} autoComplete="name" onChange={(e) => setName(e.target.value)} /></label>
      <label className="field">가입한 이메일<input type="email" value={email} autoComplete="email" onChange={(e) => setEmail(e.target.value)} /></label>
      {err && <p className="form-error">{err}</p>}
      {result && <p className="welcome">아이디는 <b>{result}</b> 예요. 가입 이메일로도 보냈어요(가린 값). <Link to="/login">로그인</Link></p>}
      <button type="submit" className="btn-main" disabled={busy || !name.trim() || !email.trim()}>찾기</button>
    </form>
  )
}

function Reset() {
  const [loginId, setLoginId] = useState(''); const [email, setEmail] = useState('')
  const [vid, setVid] = useState<number | null | undefined>(undefined); const [demo, setDemo] = useState<string | null>(null)
  const [code, setCode] = useState(''); const [pw, setPw] = useState(''); const [pw2, setPw2] = useState('')
  const [err, setErr] = useState<string | null>(null); const [done, setDone] = useState(false); const [busy, setBusy] = useState(false)
  const run = (p: Promise<unknown>) => { setBusy(true); setErr(null); p.catch((e) => setErr(errText(e))).finally(() => setBusy(false)) }
  if (done) return <p className="welcome">비밀번호를 바꿨어요. 모든 기기에서 로그아웃됐고, 잠겨 있었다면 풀렸어요. <Link to="/login">로그인</Link></p>
  return (
    <form onSubmit={(e) => e.preventDefault()}>
      <label className="field">아이디<input value={loginId} autoComplete="username" disabled={vid !== undefined} onChange={(e) => setLoginId(e.target.value)} /></label>
      <label className="field">가입한 이메일<input type="email" value={email} autoComplete="email" disabled={vid !== undefined} onChange={(e) => setEmail(e.target.value)} /></label>
      {vid === undefined ? (
        <button type="button" className="btn-main" disabled={busy || !loginId.trim() || !email.trim()} onClick={() => run(
          sendResetCode(loginId.trim(), email.trim()).then((r) => { setVid(r.verificationId); setDemo(r.demoCode ?? null) }))}>확인 코드 받기</button>
      ) : (<>
        <p className="hint">아이디와 이메일이 맞으면 확인 코드를 보냈어요 (10분 안에 입력).</p>
        {demo && <p className="hint">데모 모드: 메일 대신 화면에 보여 줘요 → <b>{demo}</b></p>}
        <label className="field">확인 코드 6자리<input value={code} inputMode="numeric" maxLength={6} onChange={(e) => setCode(e.target.value)} /></label>
        <label className="field">새 비밀번호 (영문·숫자 포함 8~20자)<input type="password" value={pw} autoComplete="new-password" onChange={(e) => setPw(e.target.value)} /></label>
        <label className="field">새 비밀번호 확인<input type="password" value={pw2} autoComplete="new-password" onChange={(e) => setPw2(e.target.value)} /></label>
        {pw2 && pw !== pw2 && <p className="form-error">새 비밀번호가 서로 달라요</p>}
        <button type="button" className="btn-main" disabled={busy || code.length !== 6 || !pw || pw !== pw2} onClick={() => run(
          resetPassword(vid, email.trim(), code, pw).then(() => setDone(true)))}>비밀번호 바꾸기</button>
        <button type="button" className="btn-link" onClick={() => { setVid(undefined); setCode('') }}>처음부터</button>
      </>)}
      {err && <p className="form-error">{err}</p>}
    </form>
  )
}
