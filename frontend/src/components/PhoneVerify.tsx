import { useState } from 'react'
import { ApiError, sendPhoneCode, verifyPhone } from '../api/auth'
import { formatPhone } from './phone'
import DemoMailboxHint from './DemoMailboxHint'

/**
 * 휴대폰 번호 + 인증번호(문자) 확인. 확인되면 onVerified(인증ID), 번호를 바꾸면 onVerified(null)로 다시 해야 해요.
 * 데모: 실제 문자 대신 가짜 문자가 Mailpit 데모 메일함(http://localhost:8025)으로 가요. 화면에는 번호를 보여 주지 않아요(2026-12-24 보안 점검)
 * ⚠️ 번호 소유 확인일 뿐 법적 본인 인증(PASS 등)은 아니에요
 */
export default function PhoneVerify({ phone, onPhone, verifiedId, onVerified, change = false, error }: {
  phone: string
  onPhone: (v: string) => void
  verifiedId: number | null
  onVerified: (id: number | null) => void
  change?: boolean
  error?: string | false
}) {
  const [sentId, setSentId] = useState<number | null>(null)
  const [code, setCode] = useState('')
  const [info, setInfo] = useState<string | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const valid = /^01[016789]\d{7,8}$/.test(phone.replace(/\D/g, ''))
  const fail = (e: unknown, fallback: string) => setProblem(e instanceof ApiError ? e.problems.join(' ') : fallback)

  const send = async () => {
    setProblem(null); setBusy(true)
    try {
      const r = await sendPhoneCode(phone, change)
      setSentId(r.verificationId); setCode(''); onVerified(null)
      setInfo('인증번호를 문자로 보냈어요. 3분 안에 입력해 주세요.')
    } catch (e) { fail(e, '인증번호를 보내지 못했어요') } finally { setBusy(false) }
  }

  const check = async () => {
    if (sentId == null) return
    setProblem(null); setBusy(true)
    try {
      await verifyPhone(sentId, phone, code.trim())
      onVerified(sentId); setInfo(null)
    } catch (e) { fail(e, '인증번호를 확인하지 못했어요') } finally { setBusy(false) }
  }

  return (
    <div className="field">
      <span>휴대폰 번호</span>
      <div className="inline">
        <input type="tel" value={phone} autoComplete="tel" placeholder="010-1234-5678" disabled={verifiedId != null}
               inputMode="tel" maxLength={13}
               onChange={(e) => { onPhone(formatPhone(e.target.value)); setSentId(null); setInfo(null); onVerified(null) }} />
        {verifiedId == null && (
          <button type="button" className="btn-sub" onClick={send} disabled={busy || !valid}>{sentId == null ? '인증번호 받기' : '다시 받기'}</button>
        )}
      </div>
      {verifiedId != null ? (
        <p className="field-info">휴대폰 인증을 마쳤어요. <button type="button" className="link small" onClick={() => { onVerified(null); setSentId(null) }}>번호 바꾸기</button></p>
      ) : sentId != null && (
        <div className="inline">
          <input inputMode="numeric" maxLength={6} value={code} autoComplete="one-time-code" placeholder="인증번호 6자리" aria-label="휴대폰 인증번호"
                 onChange={(e) => setCode(e.target.value.replace(/\D/g, ''))} />
          <button type="button" className="btn-sub" onClick={check} disabled={busy || code.length !== 6}>확인</button>
        </div>
      )}
      {info && <p className="field-info">{info}</p>}
      {info && <DemoMailboxHint />}
      {problem && <p className="field-error">{problem}</p>}
      {error && <p className="field-error">{error}</p>}
    </div>
  )
}
