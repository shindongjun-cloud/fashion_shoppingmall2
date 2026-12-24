import { useEffect, useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router'
import { adminLogin, fetchLoginOptions, requestLoginCode, type LoginOptions } from '../api/admin'
import { ApiError } from '../api/auth'
import { useAdmin } from './useAdmin'
import DemoMailboxHint from '../components/DemoMailboxHint'

// 관리자 로그인. 5번 틀리면 잠겨요.
// - 데모(CODE): 아이디 + 비밀번호 → [인증번호 받기] → 관리자 이메일(데모 메일함)로 온 6자리 입력 (2026-12-17 결정,
//   2026-12-24 보안 점검 뒤 화면 표시·데모 계정 이메일 안내를 없앴어요)
// - 실제 운영(OTP): 이메일 + 비밀번호 + OTP 앱 6자리. 처음 받은 임시 비밀번호로 들어올 때는 OTP를 비워요
export default function AdminLoginPage() {
  const { reload } = useAdmin()
  const navigate = useNavigate()
  const [opts, setOpts] = useState<LoginOptions | null>(null)
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [otp, setOtp] = useState('')
  const [showPw, setShowPw] = useState(false)   // 붙여 넣은 값 확인용 (자동 완성 글자가 섞였는지)
  const [sent, setSent] = useState(false)   // 인증번호를 보냈는지 (번호는 메일함으로만 가요)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const code = opts?.mode === 'CODE'

  useEffect(() => {
    fetchLoginOptions().then(setOpts, () => setOpts({ mode: 'OTP' }))
  }, [])

  const getCode = async () => {
    if (!email.trim() || !password) { setError('아이디와 비밀번호를 먼저 입력해 주세요'); return }
    setBusy(true); setError(null)
    try {
      const r = await requestLoginCode(email.trim(), password)
      if (!r.needed) { await login(''); return }   // 임시 비밀번호(첫 설정)는 번호 없이 들어가요
      setSent(true); setOtp('')
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '인증번호를 받지 못했어요')
    } finally {
      setBusy(false)
    }
  }

  const login = async (o: string) => {
    const r = await adminLogin(email.trim(), password, o)
    await reload()
    navigate(r.stage === 'SETUP' ? '/admin/setup' : '/admin', { replace: true })
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!email.trim() || !password) { setError(code ? '아이디와 비밀번호를 입력해 주세요' : '이메일과 비밀번호를 입력해 주세요'); return }
    if (code && otp.length !== 6) { setError(sent ? '인증번호 6자리를 입력해 주세요' : '[인증번호 받기]를 눌러 주세요'); return }
    setBusy(true)
    try {
      await login(otp.trim())
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '로그인하지 못했어요. 잠시 뒤에 다시 해 주세요')
      setOtp('')
      if (code) { setSent(false); setPassword('') } else { setPassword('') }
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="auth-box" onSubmit={submit} noValidate>
      <h1>관리자 로그인</h1>
      <label className="field">
        <span>{code ? '아이디' : '이메일'}</span>
        <input value={email} onChange={(e) => { setEmail(e.target.value); setSent(false) }} autoComplete="username" autoCapitalize="none" inputMode="email" />
      </label>
      <label className="field">
        <span>비밀번호</span>
        <span className="pw-row">
          <input type={showPw ? 'text' : 'password'} value={password} onChange={(e) => { setPassword(e.target.value); setSent(false) }} autoComplete="current-password" />
          <button type="button" className="btn-sub" onClick={() => setShowPw((v) => !v)} aria-pressed={showPw}>{showPw ? '숨기기' : '보기'}</button>
        </span>
      </label>
      {code ? (
        <label className="field">
          <span>인증번호</span>
          <span className="pw-row">
            <input value={otp} onChange={(e) => setOtp(e.target.value.replace(/\D/g, '').slice(0, 6))} inputMode="numeric" autoComplete="one-time-code"
                   placeholder="6자리" disabled={!sent} />
            <button type="button" className="btn-sub" onClick={() => void getCode()} disabled={busy}>{sent ? '다시 받기' : '인증번호 받기'}</button>
          </span>
        </label>
      ) : (
        <label className="field">
          <span>OTP 6자리</span>
          <input value={otp} onChange={(e) => setOtp(e.target.value.replace(/\D/g, '').slice(0, 6))}
                 inputMode="numeric" autoComplete="one-time-code" placeholder="OTP 앱에 보이는 숫자" />
        </label>
      )}
      {code && sent && <p className="field-info">관리자 이메일로 인증번호를 보냈어요 (5분 안에 입력).</p>}
      {code && sent && <DemoMailboxHint />}
      {!code && <p className="field-info">처음 받은 임시 비밀번호로 들어올 때는 OTP를 비워 두세요. 다음 화면에서 OTP 앱을 등록해요.</p>}
      {error && <div className="form-error"><p>{error}</p></div>}
      <button type="submit" className="btn-main" disabled={busy}>{busy ? '확인 중…' : '로그인'}</button>
    </form>
  )
}
