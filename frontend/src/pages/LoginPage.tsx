import { useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router'
import { ApiError, login } from '../api/auth'
import { useAuth } from '../auth/AuthContext'

// 로그인 뒤 돌아갈 곳: 우리 사이트 안의 주소만 (다른 사이트로 보내는 피싱 링크 막기)
// 로그인 뒤 돌아갈 곳은 이 사이트 안의 경로만: "/"로 시작하고, "//"·"/\\"(다른 사이트로 읽힐 수 있는 모양),
// 역슬래시·공백·제어 문자가 없어야 해요 (2026-12-24 보안 점검 3차 권고, 지금도 화면 안 이동이라 밖으로는 못 나가요)
function safeNext(next: string | null): string {
  return next && /^\/(?![/\\])[^\\\s\u0000-\u001f]*$/.test(next) ? next : '/'
}

export default function LoginPage() {
  const { me, setMe } = useAuth()
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const next = safeNext(params.get('next'))
  const [loginId, setLoginId] = useState('')
  const [password, setPassword] = useState('')
  const [remember, setRemember] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  if (me) return <Navigate to={next} replace />

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!loginId.trim() || !password) {
      setError('아이디와 비밀번호를 입력해 주세요')
      return
    }
    setBusy(true)
    try {
      setMe(await login(loginId.trim(), password, remember))
      navigate(next, { replace: true })
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '로그인하지 못했어요. 잠시 뒤에 다시 해 주세요')
      setPassword('')
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="auth-box" onSubmit={submit} noValidate>
      <h1>로그인</h1>
      <label className="field">
        <span>아이디</span>
        <input value={loginId} onChange={(e) => setLoginId(e.target.value)} autoComplete="username" autoCapitalize="none" />
      </label>
      <label className="field">
        <span>비밀번호</span>
        <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" />
      </label>
      <label className="check">
        <input type="checkbox" checked={remember} onChange={(e) => setRemember(e.target.checked)} />
        로그인 상태 유지
      </label>
      <p className="field-info">공용 컴퓨터에서는 체크하지 마세요. 체크하지 않으면 브라우저를 닫거나 12시간이 지나면 로그아웃돼요.</p>
      {error && <div className="form-error"><p>{error}</p></div>}
      <button type="submit" className="btn-main" disabled={busy}>{busy ? '확인 중…' : '로그인'}</button>
      <p className="auth-alt"><Link to="/find-id">아이디 찾기</Link> · <Link to="/password-reset">비밀번호 재설정</Link></p>
      <p className="auth-alt">아직 회원이 아닌가요? <Link to="/signup">회원가입</Link></p>
      <p className="auth-alt">비회원으로 주문했나요? <Link to="/guest/lookup">비회원 주문 조회</Link></p>
    </form>
  )
}
