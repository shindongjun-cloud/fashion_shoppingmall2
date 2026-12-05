import { useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router'
import { adminLogin } from '../api/admin'
import { ApiError } from '../api/auth'
import { useAdmin } from './useAdmin'

// 관리자 로그인: 이메일 + 비밀번호 + OTP 6자리. 5번 틀리면 잠겨요.
// 처음 받은 임시 비밀번호로 들어올 때는 OTP가 아직 없어서 비워 둬요.
export default function AdminLoginPage() {
  const { reload } = useAdmin()
  const navigate = useNavigate()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [otp, setOtp] = useState('')
  const [showPw, setShowPw] = useState(false)   // 붙여 넣은 값 확인용 (자동 완성 글자가 섞였는지)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!email.trim() || !password) {
      setError('이메일과 비밀번호를 입력해 주세요')
      return
    }
    setBusy(true)
    try {
      const r = await adminLogin(email.trim(), password, otp.trim())
      await reload()
      navigate(r.stage === 'SETUP' ? '/admin/setup' : '/admin/customers', { replace: true })
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '로그인하지 못했어요. 잠시 뒤에 다시 해 주세요')
      setPassword('')
      setOtp('')
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="auth-box" onSubmit={submit} noValidate>
      <h1>관리자 로그인</h1>
      <label className="field">
        <span>이메일</span>
        <input value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="username" autoCapitalize="none" inputMode="email" />
      </label>
      <label className="field">
        <span>비밀번호</span>
        <span className="pw-row">
          <input type={showPw ? 'text' : 'password'} value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" />
          <button type="button" className="btn-sub" onClick={() => setShowPw((v) => !v)} aria-pressed={showPw}>{showPw ? '숨기기' : '보기'}</button>
        </span>
      </label>
      <label className="field">
        <span>OTP 6자리</span>
        <input value={otp} onChange={(e) => setOtp(e.target.value.replace(/\D/g, '').slice(0, 6))}
               inputMode="numeric" autoComplete="one-time-code" placeholder="OTP 앱에 보이는 숫자" />
      </label>
      <p className="field-info">처음 받은 임시 비밀번호로 들어올 때는 OTP를 비워 두세요. 다음 화면에서 OTP 앱을 등록해요.</p>
      {error && <div className="form-error"><p>{error}</p></div>}
      <button type="submit" className="btn-main" disabled={busy}>{busy ? '확인 중…' : '로그인'}</button>
    </form>
  )
}
