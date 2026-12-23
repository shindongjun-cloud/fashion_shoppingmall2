import { Fragment, useCallback, useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import {
  LIMIT_UNIT_LABEL, PERMISSION_GROUP_LABEL, changeGrant, changeRoleStatus, fetchRoles,
  type PermissionInfo, type RoleGrant, type RoleInfo, type RoleMatrix,
} from '../api/staff'
import ReverifyField from './ReverifyField'
import { shortDt } from './orderQuery'

type Edit =
  | { kind: 'GRANT'; role: RoleInfo; perm: PermissionInfo; grant: RoleGrant | undefined }
  | { kind: 'ROLE'; role: RoleInfo }

// 역할 권한 (관리자 계정 화면 아래, 최고 관리자만). 칸을 눌러 부여·회수·한도를 바꿔요. 고친 기록은 새 버전 행 + 감사 로그로 남아요
export default function RolePermissions() {
  const [m, setM] = useState<RoleMatrix | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [edit, setEdit] = useState<Edit | null>(null)
  const [msg, setMsg] = useState<string | null>(null)
  const load = useCallback(() => {
    fetchRoles().then((d) => { setM(d); setError(null) }, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요'))
  }, [])
  useEffect(load, [load])

  const grantOf = (role: string, perm: string) => m?.grants.find((g) => g.role === role && g.permission === perm)
  const groups = m ? [...new Set(m.permissions.map((p) => p.group))] : []

  return (
    <section className="role-perm">
      <h2 className="section-title">역할 권한</h2>
      <p className="admin-muted">역할마다 할 수 있는 일이에요. 칸을 누르면 부여·회수하거나 승인 한도를 바꿔요. 바꾸면 그 역할 직원의 다음 클릭부터 바로 적용돼요.
        최고 관리자 역할은 잘못 회수하면 되돌릴 사람이 없어서 바꾸지 않아요.</p>
      {error && <div className="form-error"><p>{error}</p></div>}
      {msg && <p className="work-note ok">{msg}</p>}
      {m && (
        <div className="admin-table-wrap">
          <table className="admin-table role-perm-table">
            <thead>
              <tr>
                <th>권한</th>
                {m.roles.map((r) => (
                  <th key={r.code} className={r.active ? '' : 'muted'}>
                    {r.name}{r.superAdmin && ' ★'}<br />
                    <small className="admin-muted">{r.active ? `직원 ${r.admins}명` : '중지'}</small>
                    {!r.superAdmin && (r.active ? r.admins === 0 : true) &&
                      <><br /><button type="button" className="btn-link" onClick={() => { setMsg(null); setEdit({ kind: 'ROLE', role: r }) }}>
                        {r.active ? '역할 중지' : '다시 사용'}</button></>}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {groups.map((g) => (
                <Fragment key={g}>
                  <tr className="role-perm-group"><td colSpan={m.roles.length + 1}>{PERMISSION_GROUP_LABEL[g] ?? g}</td></tr>
                  {m.permissions.filter((p) => p.group === g).map((p) => (
                    <tr key={p.code}>
                      <td title={p.description ?? ''}>{p.name}
                        {p.approval && <small className="admin-muted"> · 승인</small>}{p.privacy && <small className="admin-muted"> · 개인정보</small>}
                      </td>
                      {m.roles.map((r) => {
                        const gr = grantOf(r.code, p.code)
                        const on = !!gr?.granted
                        const label = on ? (p.approval && gr?.limit != null ? `${Number(gr.limit).toLocaleString()}${LIMIT_UNIT_LABEL[p.limitUnit] ?? ''}` : '✓') : '–'
                        return (
                          <td key={r.code} data-label={r.name} className={`role-perm-cell ${on ? 'on' : ''}`}>
                            {r.superAdmin || !r.active ? <span>{label}</span>
                              : <button type="button" className="role-perm-btn" aria-label={`${r.name} ${p.name} ${on ? '부여됨' : '없음'}`}
                                  title={gr ? `${shortDt(gr.since)} ${gr.by ?? ''}` : ''}
                                  onClick={() => { setMsg(null); setEdit({ kind: 'GRANT', role: r, perm: p, grant: gr }) }}>{label}</button>}
                          </td>
                        )
                      })}
                    </tr>
                  ))}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {edit && <EditDialog edit={edit} onClose={() => setEdit(null)} onDone={(t) => { setEdit(null); setMsg(t); load() }} />}
    </section>
  )
}

function EditDialog({ edit, onClose, onDone }: { edit: Edit; onClose: () => void; onDone: (text: string) => void }) {
  const isGrant = edit.kind === 'GRANT'
  const nowOn = isGrant && !!edit.grant?.granted
  const [grant, setGrant] = useState(isGrant ? !nowOn || edit.perm.approval : true)
  const [limit, setLimit] = useState(isGrant && edit.grant?.limit != null ? String(Number(edit.grant.limit)) : '')
  const [reason, setReason] = useState('')
  const [otp, setOtp] = useState('')
  const [needOtp, setNeedOtp] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const title = isGrant ? `${edit.role.name} · ${edit.perm.name}` : `${edit.role.name} 역할 ${edit.role.active ? '중지' : '다시 사용'}`
  const unit = isGrant ? LIMIT_UNIT_LABEL[edit.perm.limitUnit] ?? '' : ''
  const submit = async () => {
    setBusy(true); setError(null)
    try {
      if (isGrant) {
        await changeGrant(edit.role.code, edit.perm.code, grant, grant && edit.perm.approval ? Number(limit) : null, reason.trim(), otp)
        onDone(`${title}: ${grant ? (nowOn ? '한도를 바꿨어요' : '부여했어요') : '회수했어요'}`)
      } else {
        await changeRoleStatus(edit.role.code, !edit.role.active, reason.trim(), otp)
        onDone(`${edit.role.name} 역할을 ${edit.role.active ? '중지했어요 (부여 권한은 모두 회수)' : '다시 사용해요 (필요한 권한을 다시 부여해 주세요)'}`)
      }
    } catch (e) {
      const t = e instanceof ApiError ? e.message : '처리하지 못했어요'
      if (t.startsWith('OTP_REQUIRED')) { setNeedOtp(true); setError('다시 확인해 주세요 (10분 동안 유지)') } else setError(t)
    } finally { setBusy(false) }
  }
  const limitBad = isGrant && grant && edit.perm.approval && !(Number(limit) > 0)
  return (
    <div className="reason-dialog" role="dialog" aria-label={title}>
      <div>
        <strong>{title}</strong>
        {isGrant && <p className="admin-muted">{edit.perm.description}</p>}
        {isGrant && (
          <div className="role-perm-choice">
            <label><input type="radio" checked={grant} onChange={() => setGrant(true)} /> {nowOn && edit.perm.approval ? '부여 유지(한도 변경)' : '부여'}</label>
            <label><input type="radio" checked={!grant} onChange={() => setGrant(false)} disabled={!edit.grant} /> 회수</label>
          </div>
        )}
        {isGrant && grant && edit.perm.approval && (
          <label className="claim-field">승인 한도{unit && ` (${unit})`}
            <input inputMode="decimal" value={limit} onChange={(e) => setLimit(e.target.value.replace(/[^0-9.]/g, ''))} placeholder="예: 50000" />
          </label>
        )}
        {!isGrant && <p className="admin-muted">{edit.role.active ? '이 역할에 부여된 권한을 모두 회수하고 역할을 중지해요. 그 역할 직원이 없을 때만 돼요.'
          : '역할을 다시 사용해요. 회수된 권한은 그대로라서 필요한 권한을 다시 부여해 주세요.'}</p>}
        <label className="claim-field">사유<input value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} placeholder="예: 업무 분장 변경(팀장 요청)" /></label>
        {needOtp && <ReverifyField className="claim-field" label="내 OTP 6자리" value={otp} onChange={setOtp} />}
        {error && <div className="form-error"><p>{error}</p></div>}
        <div className="reason-dialog-actions">
          <button type="button" className="btn-dark" disabled={busy || !reason.trim() || limitBad || (needOtp && otp.length !== 6)} onClick={submit}>저장</button>
          <button type="button" className="btn-sub" onClick={onClose}>닫기</button>
        </div>
      </div>
    </div>
  )
}
