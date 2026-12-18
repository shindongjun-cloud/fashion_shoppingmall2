import { useEffect, useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router'
import QRCode from 'qrcode'
import { completeSetup, fetchLoginOptions, fetchSetupInfo, type SetupInfo } from '../api/admin'
import { ApiError } from '../api/auth'
import { useAdmin } from './useAdmin'

// 첫 로그인 설정 (AD-73): ① 새 비밀번호 ② OTP 앱 등록 ③ 보안 서약 → 끝나야 다른 화면을 써요
// 데모(인증번호 로그인)는 ② OTP 앱 등록을 건너뛰어요
export default function AdminSetupPage() {
  const { reload } = useAdmin()
  const navigate = useNavigate()
  const [info, setInfo] = useState<SetupInfo | null>(null)
  const [qr, setQr] = useState<string | null>(null)
  const [pw, setPw] = useState('')
  const [pw2, setPw2] = useState('')
  const [otp, setOtp] = useState('')
  const [agree, setAgree] = useState(false)
  const [problems, setProblems] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const [codeMode, setCodeMode] = useState(false)

  useEffect(() => { fetchLoginOptions().then((o) => setCodeMode(o.mode === 'CODE'), () => setCodeMode(false)) }, [])

  useEffect(() => {
    let alive = true
    fetchSetupInfo()
      .then(async (i) => {
        // QR 그림은 브라우저 안에서 만들어요 (비밀값을 다른 서비스로 보내지 않게)
        const url = await QRCode.toDataURL(i.otpauthUri, { margin: 1, width: 200 })
        if (alive) { setInfo(i); setQr(url) }
      })
      .catch((e) => { if (alive) setProblems([e instanceof ApiError ? e.message : '설정 정보를 불러오지 못했어요']) })
    return () => { alive = false }
  }, [])

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    const p: string[] = []
    if (pw.length < 12) p.push('새 비밀번호는 12자 이상이어야 해요')
    else if (pw !== pw2) p.push('새 비밀번호 두 칸이 달라요')
    if (!codeMode && otp.length !== 6) p.push('OTP 앱에 보이는 6자리를 입력해 주세요')
    if (!agree) p.push('보안 서약에 동의해 주세요')
    setProblems(p)
    if (p.length) return
    setBusy(true)
    try {
      await completeSetup(pw, otp, agree)
      await reload()
      navigate('/admin/customers', { replace: true })
    } catch (err) {
      setProblems(err instanceof ApiError ? err.problems : ['저장하지 못했어요. 잠시 뒤에 다시 해 주세요'])
      setOtp('')
    } finally {
      setBusy(false)
    }
  }

  if (!info) {
    return problems.length ? <div className="auth-box"><div className="form-error"><p>{problems[0]}</p></div></div>
      : <p className="admin-muted">불러오는 중…</p>
  }

  // 사람이 읽기 쉽게 4글자씩 띄워 보여 줘요 (앱에는 띄어 써도 돼요)
  const spaced = info.otpSecret.replace(/(.{4})/g, '$1 ').trim()

  return (
    <form className="auth-box wide" onSubmit={submit} noValidate>
      <h1>처음 로그인 설정</h1>
      <p className="field-info">{info.email} 계정을 쓰기 전에 {codeMode ? '두' : '세'} 가지를 마쳐 주세요. 끝나기 전에는 다른 관리자 화면이 열리지 않아요.</p>

      <h2 className="admin-step">① 새 비밀번호</h2>
      <label className="field">
        <span>새 비밀번호 (12자 이상, 영문 + 숫자, 임시 비밀번호와 달라야 해요)</span>
        <input type="password" value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="new-password" />
      </label>
      <label className="field">
        <span>새 비밀번호 확인</span>
        <input type="password" value={pw2} onChange={(e) => setPw2(e.target.value)} autoComplete="new-password" />
      </label>

      {!codeMode && <>
      <h2 className="admin-step">② OTP 앱 등록</h2>
      <p className="field-info">휴대폰에 Google Authenticator 또는 Microsoft Authenticator를 설치하고 아래 QR을 찍어요.
        QR을 못 찍으면 앱에서 "설정 키 입력"을 골라 키를 직접 넣어요(시간 기준).</p>
      <div className="otp-box">
        {qr && <img src={qr} alt="OTP 등록 QR 코드" width={180} height={180} />}
        <div>
          <span className="admin-muted">설정 키</span>
          <code className="otp-key">{spaced}</code>
        </div>
      </div>
      <label className="field">
        <span>앱에 보이는 6자리</span>
        <input value={otp} onChange={(e) => setOtp(e.target.value.replace(/\D/g, '').slice(0, 6))}
               inputMode="numeric" autoComplete="one-time-code" />
      </label>
      </>}

      <h2 className="admin-step">{codeMode ? '②' : '③'} {info.pledgeTitle}</h2>
      <pre className="terms-text">{info.pledgeContent}</pre>
      <label className="check">
        <input type="checkbox" checked={agree} onChange={(e) => setAgree(e.target.checked)} />
        위 내용을 읽었고 지키겠습니다
      </label>

      {problems.length > 0 && <div className="form-error">{problems.map((p) => <p key={p}>{p}</p>)}</div>}
      <button type="submit" className="btn-main" disabled={busy}>{busy ? '저장 중…' : '설정 마치기'}</button>
    </form>
  )
}
