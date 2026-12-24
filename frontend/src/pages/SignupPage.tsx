import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate } from 'react-router'
import { ApiError, fetchSignupTerms, sendSignupCode, signup, type Terms } from '../api/auth'
import PhoneVerify from '../components/PhoneVerify'
import DemoMailboxHint from '../components/DemoMailboxHint'
import { useAuth } from '../auth/AuthContext'

type Field = 'email' | 'code' | 'name' | 'birthDate' | 'phone' | 'loginId' | 'password' | 'password2' | 'agree'
type Errors = Partial<Record<Field, string>>

// 서버가 돌려준 문제를 어느 칸 아래에 보여 줄지 (문구에 들어 있는 말로 고르고, 못 고르면 버튼 위에)
const FIELD_WORDS: [Field, RegExp][] = [
  ['code', /인증|코드/],
  ['email', /이메일/],
  ['loginId', /아이디/],
  ['password', /비밀번호/],
  ['birthDate', /생년월일|만 19세/],
  ['phone', /휴대폰/],
  ['name', /이름/],
  ['agree', /약관/],
]

const LOGIN_ID = /^[a-z][a-z0-9]{3,15}$/
const PASSWORD = /^(?=.*[A-Za-z])(?=.*[0-9]).{8,20}$/

function age(birth: string): number {
  const b = new Date(birth + 'T00:00:00')
  const t = new Date()
  let a = t.getFullYear() - b.getFullYear()
  if (t.getMonth() < b.getMonth() || (t.getMonth() === b.getMonth() && t.getDate() < b.getDate())) a--
  return a
}

// 회원가입: ① 이메일 인증 코드 받기 ② 정보 입력 + 약관 동의 → 가입하면 바로 로그인
export default function SignupPage() {
  const { me, setMe } = useAuth()
  const navigate = useNavigate()
  const [terms, setTerms] = useState<Terms[]>([])
  const [f, setF] = useState({ email: '', code: '', name: '', birthDate: '', phone: '', loginId: '', password: '', password2: '' })
  const [agree, setAgree] = useState<Record<string, boolean>>({})
  const [openTerms, setOpenTerms] = useState<string | null>(null)
  const [verificationId, setVerificationId] = useState<number | null>(null)
  const [phoneVerificationId, setPhoneVerificationId] = useState<number | null>(null)
  const [codeInfo, setCodeInfo] = useState<string | null>(null)
  const [errors, setErrors] = useState<Errors>({})
  const [general, setGeneral] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  // 방금 여기서 가입했으면 아래 "이미 로그인 → /my" 이동을 건너뛰어요 (환영 문구를 담아 직접 이동하니까)
  const [justSignedUp, setJustSignedUp] = useState(false)

  useEffect(() => {
    const ctrl = new AbortController()
    fetchSignupTerms(ctrl.signal).then(setTerms).catch(() => {})
    return () => ctrl.abort()
  }, [])

  if (me && !justSignedUp) return <Navigate to="/my" replace />

  // 칸을 고치면 그 칸의 빨간 안내는 바로 지워요
  const clearError = (k: Field) => setErrors((er) => (er[k] ? { ...er, [k]: undefined } : er))
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => {
    setF((s) => ({ ...s, [k]: e.target.value }))
    clearError(k)
  }
  const allAgreed = terms.length > 0 && terms.every((t) => agree[t.type])
  const showServerProblems = (problems: string[]) => {
    const next: Errors = {}
    const rest: string[] = []
    for (const p of problems) {
      const hit = FIELD_WORDS.find(([, re]) => re.test(p))
      if (hit && !next[hit[0]]) next[hit[0]] = p
      else rest.push(p)
    }
    setErrors(next)
    setGeneral(rest)
  }

  const requestCode = async () => {
    setGeneral([])
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(f.email.trim())) {
      setErrors({ email: '이메일 형식이 아니에요' })
      return
    }
    setBusy(true)
    try {
      const r = await sendSignupCode(f.email.trim())
      setVerificationId(r.verificationId)
      setErrors({})
      setCodeInfo('인증 코드를 메일로 보냈어요. 10분 안에 입력해 주세요.')
    } catch (e) {
      showServerProblems(e instanceof ApiError ? e.problems : ['인증 코드를 보내지 못했어요'])
    } finally {
      setBusy(false)
    }
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    const err: Errors = {}
    if (verificationId == null) err.email = '먼저 인증 코드를 받아 주세요'
    if (!/^\d{6}$/.test(f.code.trim())) err.code = '메일로 받은 6자리 숫자를 입력해 주세요'
    if (!f.name.trim()) err.name = '이름을 적어 주세요'
    if (!f.birthDate) err.birthDate = '생년월일을 골라 주세요'
    else if (age(f.birthDate) < 19) err.birthDate = '만 19세 이상만 가입할 수 있어요'
    if (!/^01[016789]\d{7,8}$/.test(f.phone.replace(/\D/g, ''))) err.phone = '휴대폰 번호를 확인해 주세요 (예: 010-1234-5678)'
    else if (phoneVerificationId == null) err.phone = '휴대폰 인증번호를 받아 확인해 주세요'
    if (!LOGIN_ID.test(f.loginId)) err.loginId = '영문 소문자로 시작하는 영문 소문자·숫자 4~16자예요'
    if (!PASSWORD.test(f.password)) err.password = '영문과 숫자를 섞어 8~20자로 적어 주세요'
    if (f.password !== f.password2) err.password2 = '비밀번호가 서로 달라요'
    if (terms.some((t) => t.required && !agree[t.type])) err.agree = '필수 약관에 모두 동의해 주세요'
    setErrors(err)
    setGeneral([])
    if (Object.keys(err).length > 0) return

    setBusy(true)
    try {
      const result = await signup({
        verificationId: verificationId!, code: f.code.trim(), email: f.email.trim(), name: f.name.trim(),
        birthDate: f.birthDate, phone: f.phone, loginId: f.loginId, password: f.password,
        agreeService: !!agree.SERVICE, agreePrivacy: !!agree.PRIVACY, agreePurchase: !!agree.PURCHASE, agreeMarketing: !!agree.MARKETING,
        phoneVerificationId,
      })
      setJustSignedUp(true)
      setMe(result)
      navigate('/my', { replace: true, state: { welcome: true } })
    } catch (e) {
      showServerProblems(e instanceof ApiError ? e.problems : ['가입하지 못했어요. 잠시 뒤에 다시 해 주세요'])
    } finally {
      setBusy(false)
    }
  }

  const fieldError = (k: Field) => errors[k] && <p className="field-error">{errors[k]}</p>

  return (
    <form className="auth-box" onSubmit={submit} noValidate>
      <h1>회원가입</h1>

      <div className="field">
        <label htmlFor="signup-email">이메일</label>
        <div className="inline">
          <input id="signup-email" type="email" value={f.email} onChange={set('email')} autoComplete="email" disabled={verificationId != null} />
          <button type="button" className="btn-sub" onClick={requestCode} disabled={busy}>
            {verificationId == null ? '인증 코드 받기' : '다시 받기'}
          </button>
        </div>
        {fieldError('email')}
        {codeInfo && <p className="field-info">{codeInfo}</p>}
        {codeInfo && <DemoMailboxHint what="인증 코드" />}
      </div>
      {verificationId != null && (
        <button type="button" className="link small" onClick={() => { setVerificationId(null); setCodeInfo(null) }}>이메일 바꾸기</button>
      )}

      <label className="field">
        <span>인증 코드</span>
        <input inputMode="numeric" maxLength={6} value={f.code} onChange={set('code')} autoComplete="one-time-code" />
        {fieldError('code')}
      </label>
      <label className="field">
        <span>이름</span>
        <input value={f.name} onChange={set('name')} autoComplete="name" maxLength={30} />
        {fieldError('name')}
      </label>
      <label className="field">
        <span>생년월일</span>
        <input type="date" value={f.birthDate} onChange={set('birthDate')} autoComplete="bday" />
        {fieldError('birthDate')}
      </label>
      <PhoneVerify phone={f.phone} onPhone={(v) => { setF((s) => ({ ...s, phone: v })); clearError('phone') }}
                   verifiedId={phoneVerificationId} onVerified={(id) => { setPhoneVerificationId(id); if (id != null) clearError('phone') }}
                   error={errors.phone} />
      <label className="field">
        <span>아이디</span>
        <input value={f.loginId} onChange={(e) => { setF((s) => ({ ...s, loginId: e.target.value.toLowerCase() })); clearError('loginId') }} autoComplete="username" maxLength={16} />
        {fieldError('loginId')}
      </label>
      <label className="field">
        <span>비밀번호</span>
        <input type="password" value={f.password} onChange={set('password')} autoComplete="new-password" maxLength={20} />
        {fieldError('password')}
      </label>
      <label className="field">
        <span>비밀번호 확인</span>
        <input type="password" value={f.password2} onChange={set('password2')} autoComplete="new-password" maxLength={20} />
        {fieldError('password2')}
      </label>

      <fieldset className="agree">
        <legend>약관 동의</legend>
        <label className="check all">
          <input type="checkbox" checked={allAgreed}
                 onChange={(e) => { setAgree(Object.fromEntries(terms.map((t) => [t.type, e.target.checked]))); clearError('agree') }} />
          전체 동의
        </label>
        {terms.map((t) => (
          <div key={t.type} className="agree-row">
            <label className="check">
              <input type="checkbox" checked={!!agree[t.type]} onChange={(e) => { setAgree((a) => ({ ...a, [t.type]: e.target.checked })); clearError('agree') }} />
              <span className={t.required ? 'req' : 'opt'}>{t.required ? '[필수]' : '[선택]'}</span> {t.title}
            </label>
            <button type="button" className="link small" onClick={() => setOpenTerms((o) => (o === t.type ? null : t.type))}>
              {openTerms === t.type ? '접기' : '보기'}
            </button>
            {openTerms === t.type && <pre className="terms-text">{t.content}</pre>}
          </div>
        ))}
        {fieldError('agree')}
      </fieldset>

      {general.length > 0 && <div className="form-error">{general.map((g) => <p key={g}>{g}</p>)}</div>}
      <button type="submit" className="btn-main" disabled={busy}>{busy ? '처리 중…' : '가입하기'}</button>
      <p className="auth-alt">이미 회원인가요? <Link to="/login">로그인</Link></p>
    </form>
  )
}
