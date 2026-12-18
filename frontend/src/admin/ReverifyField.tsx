import { useEffect, useState } from 'react'
import { fetchLoginOptions, requestReverifyCode } from '../api/admin'
import { ApiError } from '../api/auth'

// 개인정보 보기·계정 작업 전 재인증 칸 (10분이 지났을 때만 보여요).
// OTP 방식: OTP 앱 6자리. 데모(CODE) 방식: [인증번호 받기] → 화면에 보이는 6자리
export default function ReverifyField({ value, onChange, className, label }: {
  value: string; onChange: (v: string) => void; className?: string; label?: string
}) {
  const [mode, setMode] = useState<'OTP' | 'CODE'>('OTP')
  const [sent, setSent] = useState<string | null>(null)
  const [err, setErr] = useState<string | null>(null)
  useEffect(() => { fetchLoginOptions().then((o) => setMode(o.mode), () => setMode('OTP')) }, [])
  const getCode = () => requestReverifyCode().then((r) => { setSent(r.demoCode); setErr(null); onChange('') },
    (e) => setErr(e instanceof ApiError ? e.message : '인증번호를 받지 못했어요'))
  return (
    <label className={className}>
      <span>{mode === 'CODE' ? '인증번호 6자리' : label ?? 'OTP 6자리'}</span>
      <span className="pw-row">
        <input value={value} onChange={(e) => onChange(e.target.value.replace(/\D/g, '').slice(0, 6))} inputMode="numeric" autoComplete="one-time-code" />
        {mode === 'CODE' && <button type="button" className="btn-sub" onClick={() => void getCode()}>{sent ? '다시 받기' : '인증번호 받기'}</button>}
      </span>
      {sent && <small className="admin-muted">데모라서 화면에 보여 드려요: <b>{sent}</b> (5분)</small>}
      {err && <small className="field-error">{err}</small>}
    </label>
  )
}
