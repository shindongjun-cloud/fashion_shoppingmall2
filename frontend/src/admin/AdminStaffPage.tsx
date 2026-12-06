import { useCallback, useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import { STAFF_STATUS_LABEL, fetchStaff, reissueStaff, unlockStaff, type StaffRow } from '../api/staff'
import { shortDt } from './orderQuery'

type Action = { row: StaffRow; kind: 'UNLOCK' | 'REISSUE' }

// 관리자 계정 (최고 관리자만): 잠금 풀기, 비밀번호·OTP 초기화(임시 비밀번호는 한 번만 보여요). 본인 계정은 다른 최고 관리자가 해 줘요
export default function AdminStaffPage() {
  const [rows, setRows] = useState<StaffRow[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [action, setAction] = useState<Action | null>(null)
  const [issued, setIssued] = useState<{ name: string; email: string; tempPassword: string; expiresAt: string } | null>(null)
  const [msg, setMsg] = useState<string | null>(null)
  const load = useCallback(() => {
    fetchStaff().then((d) => { setRows(d); setError(null) }, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요'))
  }, [])
  useEffect(load, [load])

  return (
    <section>
      <h1 className="admin-title">관리자 계정</h1>
      <p className="admin-muted">5번 틀려 잠긴 계정은 잠금을 풀거나, 비밀번호·OTP를 잊었으면 초기화해요. 초기화하면 그 직원의 로그인이 모두 끊기고,
        임시 비밀번호(24시간)로 들어와 새 비밀번호·OTP 등록·보안 서약을 다시 해요. 기록은 감사 로그에 남아요.</p>
      {error && <div className="form-error"><p>{error}</p></div>}
      {msg && <p className="work-note ok">{msg}</p>}
      {issued && (
        <div className="temp-password-box">
          <p><b>{issued.name}</b> ({issued.email})의 임시 비밀번호예요. <b>이 화면을 닫으면 다시 볼 수 없어요.</b> 메신저·메일 말고 직접 전달해 주세요.</p>
          <p className="mono big">{issued.tempPassword}</p>
          <p className="admin-muted">{shortDt(issued.expiresAt)}까지 쓸 수 있어요.</p>
          <button type="button" className="btn-sub small" onClick={() => setIssued(null)}>전달했어요 (닫기)</button>
        </div>
      )}
      {rows && (
        <div className="admin-table-wrap">
          <table className="admin-table">
            <thead><tr><th>이름</th><th>이메일</th><th>역할</th><th>상태</th><th>실패</th><th>마지막 로그인</th><th></th></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.adminId} className={r.status === 'LOCKED' ? 'row-warn' : ''}>
                  <td>{r.name}{r.me && <small className="admin-muted"> (나)</small>}<br /><small className="admin-muted">{r.department ?? ''}</small></td>
                  <td className="mono">{r.email}</td>
                  <td>{r.roleName ?? '-'}{r.superAdmin && ' ★'}</td>
                  <td>{STAFF_STATUS_LABEL[r.status] ?? r.status}{r.status === 'LOCKED' && r.lockedAt && <><br /><small>{shortDt(r.lockedAt)}</small></>}
                    {r.status === 'REGISTERED' && r.tempExpiresAt && <><br /><small>임시 비밀번호 {shortDt(r.tempExpiresAt)}까지</small></>}</td>
                  <td>{r.failCount}/5</td>
                  <td>{r.lastLoginAt ? shortDt(r.lastLoginAt) : '-'}</td>
                  <td>
                    {!r.me && r.status === 'LOCKED' && <button type="button" className="btn-sub small" onClick={() => { setMsg(null); setAction({ row: r, kind: 'UNLOCK' }) }}>잠금 풀기</button>}
                    {!r.me && ['ACTIVE', 'LOCKED', 'REGISTERED'].includes(r.status) &&
                      <button type="button" className="btn-link" onClick={() => { setMsg(null); setAction({ row: r, kind: 'REISSUE' }) }}>비밀번호·OTP 초기화</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {action && <ActionDialog action={action} onClose={() => setAction(null)} onDone={(text, temp) => {
        setAction(null); setMsg(text); load()
        if (temp) setIssued({ name: action.row.name, email: action.row.email, ...temp })
      }} />}
    </section>
  )
}

function ActionDialog({ action, onClose, onDone }: {
  action: Action; onClose: () => void; onDone: (text: string, temp?: { tempPassword: string; expiresAt: string }) => void
}) {
  const [reason, setReason] = useState('')
  const [otp, setOtp] = useState('')
  const [needOtp, setNeedOtp] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const unlock = action.kind === 'UNLOCK'
  const submit = async () => {
    setBusy(true); setError(null)
    try {
      if (unlock) { await unlockStaff(action.row.adminId, reason.trim(), otp); onDone(`${action.row.name}의 잠금을 풀었어요`) }
      else { const r = await reissueStaff(action.row.adminId, reason.trim(), otp); onDone(`${action.row.name}의 비밀번호·OTP를 초기화했어요`, r) }
    } catch (e) {
      const m = e instanceof ApiError ? e.message : '처리하지 못했어요'
      if (m.startsWith('OTP_REQUIRED')) { setNeedOtp(true); setError('OTP를 다시 입력해 주세요 (10분 동안 유지)') } else setError(m)
    } finally { setBusy(false) }
  }
  return (
    <div className="reason-dialog" role="dialog" aria-label={unlock ? '잠금 풀기' : '비밀번호·OTP 초기화'}>
      <div>
        <strong>{unlock ? '잠금 풀기' : '비밀번호·OTP 초기화'} · {action.row.name}</strong>
        <p className="admin-muted">{unlock ? '비밀번호·OTP는 그대로예요. 비밀번호를 잊었으면 초기화를 써요.'
          : '임시 비밀번호를 새로 만들고 OTP를 비워요. 그 직원의 로그인은 모두 끊겨요.'}</p>
        <label className="claim-field">사유<input value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} placeholder="예: 본인 확인 후 요청(전화)" /></label>
        {needOtp && <label className="claim-field">내 OTP 6자리
          <input value={otp} onChange={(e) => setOtp(e.target.value.replace(/\D/g, '').slice(0, 6))} inputMode="numeric" autoComplete="one-time-code" /></label>}
        {error && <div className="form-error"><p>{error}</p></div>}
        <div className="reason-dialog-actions">
          <button type="button" className="btn-dark" disabled={busy || !reason.trim() || (needOtp && otp.length !== 6)} onClick={submit}>{unlock ? '잠금 풀기' : '초기화'}</button>
          <button type="button" className="btn-sub" onClick={onClose}>닫기</button>
        </div>
      </div>
    </div>
  )
}
