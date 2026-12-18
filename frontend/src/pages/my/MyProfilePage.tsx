import { useState, type ReactNode } from 'react'
import PhoneVerify from '../../components/PhoneVerify'
import { useAuth } from '../../auth/AuthContext'
import { ApiError } from '../../api/auth'
import { changeEmail, changePassword, changePhone, sendEmailChangeCode, setMarketing } from '../../api/account'
import { WithdrawalBox } from './WithdrawalBox'
import MyShell from './MyShell'

type Msg = { ok: boolean; text: string } | null
const errText = (e: unknown) => (e instanceof ApiError ? e.problems.join(' / ') : '처리하지 못했어요')

// 회원 정보 (카페24 "회원 정보 수정" 틀 참고): 왼쪽 항목 이름 + 오른쪽 값·[변경]. 바꾸는 칸은 그 줄 아래에 열려요
// 이름·생년월일은 본인 확인 값이라 여기서 바꾸지 않아요. 개인정보는 가린 값만 보여요(서버도 전체 값을 보내지 않아요)
export default function MyProfilePage() {
  return (
    <MyShell en="PROFILE" title="회원 정보">
      <ProfileForm />
      <section className="my-section">
        <h2>회원 탈퇴</h2>
        <WithdrawalBox />
      </section>
    </MyShell>
  )
}

function ProfileForm() {
  const { me, setMe } = useAuth()
  const [open, setOpen] = useState<'pw' | 'phone' | 'email' | null>(null)
  const [busy, setBusy] = useState(false)
  const [msg, setMsg] = useState<Msg>(null)
  const [cur, setCur] = useState(''); const [next, setNext] = useState(''); const [next2, setNext2] = useState('')
  const [phone, setPhone] = useState(''); const [phoneVid, setPhoneVid] = useState<number | null>(null)
  const [email, setEmail] = useState(''); const [vid, setVid] = useState<number | null>(null); const [code, setCode] = useState(''); const [demo, setDemo] = useState<string | null>(null)
  if (!me) return null
  const run = (p: () => Promise<string>) => {
    setBusy(true); setMsg(null)
    p().then((t) => setMsg({ ok: true, text: t }), (e) => setMsg({ ok: false, text: errText(e) })).finally(() => setBusy(false))
  }
  const toggle = (k: typeof open) => { setOpen((o) => (o === k ? null : k)); setVid(null); setDemo(null); setCode(''); setMsg(null) }
  const change = (k: NonNullable<typeof open>) => (
    <button type="button" className="my-btn-line" onClick={() => toggle(k)}>{open === k ? '닫기' : '변경'}</button>
  )

  return (
    <section className="my-section">
      <h2>기본 정보 <small><i className="req">*</i> 필수 항목</small></h2>
      {msg && <p className={msg.ok ? 'welcome' : 'form-error'}>{msg.text}</p>}
      <div className="my-form">
        <Row label="아이디" req>{me.loginId ?? <span className="muted">소셜 로그인 회원 (아이디 없음)</span>}</Row>
        {me.loginId && <>
          <Row label="비밀번호" req>
            <span className="muted my-dots">••••••••</span>{change('pw')}
          </Row>
          {open === 'pw' && (
            <Panel>
              <label>현재 비밀번호<input type="password" value={cur} autoComplete="current-password" onChange={(e) => setCur(e.target.value)} /></label>
              <label>새 비밀번호<input type="password" value={next} autoComplete="new-password" onChange={(e) => setNext(e.target.value)} />
                <small>영문 소문자·숫자를 함께 넣어 8~20자</small></label>
              <label>새 비밀번호 확인<input type="password" value={next2} autoComplete="new-password" onChange={(e) => setNext2(e.target.value)} />
                {next2 && next !== next2 && <small className="bad">새 비밀번호가 서로 달라요</small>}</label>
              <button type="button" className="btn-main" disabled={busy || !cur || !next || next !== next2} onClick={() => run(async () => {
                await changePassword(cur, next); setCur(''); setNext(''); setNext2(''); setOpen(null); return '비밀번호를 바꿨어요. 다른 기기는 로그아웃됐어요'
              })}>비밀번호 바꾸기</button>
            </Panel>
          )}
        </>}
        <Row label="이름" req>{me.nameMasked}<small className="muted">이름은 본인 확인 값이라 바꿀 수 없어요</small></Row>
        <Row label="휴대전화" req>{me.phoneMasked}{change('phone')}</Row>
        {open === 'phone' && (
          <Panel>
            <PhoneVerify phone={phone} onPhone={setPhone} verifiedId={phoneVid} onVerified={setPhoneVid} change />
            <small>새 번호로 받은 인증번호를 확인해야 바꿀 수 있어요. 데모라 실제 문자 대신 화면과 데모 메일함에 보여 줘요.</small>
            <button type="button" className="btn-main" disabled={busy || phoneVid == null} onClick={() => run(async () => {
              setMe(await changePhone(phone.trim(), phoneVid!)); setPhone(''); setPhoneVid(null); setOpen(null); return '휴대폰 번호를 바꿨어요'
            })}>휴대전화 바꾸기</button>
          </Panel>
        )}
        <Row label="이메일" req>{me.emailMasked}{change('email')}</Row>
        {open === 'email' && (
          <Panel>
            <label>새 이메일<input type="email" value={email} disabled={vid !== null} onChange={(e) => setEmail(e.target.value)} /></label>
            {vid === null ? (
              <button type="button" className="btn-main" disabled={busy || !email.trim()} onClick={() => run(async () => {
                const r = await sendEmailChangeCode(email.trim()); setVid(r.verificationId); setDemo(r.demoCode ?? null); return '새 이메일로 확인 코드를 보냈어요 (10분 안에 입력)'
              })}>확인 코드 받기</button>
            ) : (<>
              {demo && <small>데모 모드: 메일 대신 화면에 보여 줘요 → <b>{demo}</b></small>}
              <label>확인 코드 6자리<input value={code} inputMode="numeric" maxLength={6} onChange={(e) => setCode(e.target.value)} /></label>
              <button type="button" className="btn-main" disabled={busy || code.length !== 6} onClick={() => run(async () => {
                setMe(await changeEmail(email.trim(), vid, code)); setOpen(null); setEmail(''); setVid(null); return '이메일을 바꿨어요'
              })}>이메일 바꾸기</button>
            </>)}
          </Panel>
        )}
        <Row label="가입일">{me.joinedAt.slice(0, 10).replaceAll('-', '.')}</Row>
      </div>

      <h2>추가 정보</h2>
      <div className="my-form">
        <Row label="마케팅 수신">
          <label className="my-check">
            <input type="checkbox" checked={me.marketingAgreed} disabled={busy} onChange={() => run(async () => {
              const r = await setMarketing(!me.marketingAgreed); setMe(r); return r.marketingAgreed ? '마케팅 수신에 동의했어요' : '마케팅 수신 동의를 철회했어요'
            })} />
            이메일·문자로 할인·신상품 소식 받기 (선택)
          </label>
          <small className="muted">동의하지 않아도 주문·배송 안내는 받아요. 바꾸면 바로 적용돼요.</small>
        </Row>
      </div>
    </section>
  )
}

function Row({ label, req, children }: { label: string; req?: boolean; children: ReactNode }) {
  return (
    <div className="my-row">
      <div className="my-label">{label}{req && <i className="req">*</i>}</div>
      <div className="my-value">{children}</div>
    </div>
  )
}

function Panel({ children }: { children: ReactNode }) {
  return <div className="my-row my-panel"><div className="my-label" /><div className="my-value">{children}</div></div>
}
