import { useEffect, useState } from 'react'
import { useAuth } from '../../auth/AuthContext'
import { ApiError, fetchMe } from '../../api/auth'
import { WITHDRAW_REASONS, cancelWithdrawal, fetchMyWithdrawal, requestWithdrawal, type MyWithdrawal } from '../../api/withdrawal'

// 회원 탈퇴: 진행 중인 주문·환불이 있으면 "보류"(끝나면 자동으로 유예 7일), 없으면 바로 유예 7일. 그동안 철회할 수 있어요
export function WithdrawalBox() {
  const { setMe } = useAuth()
  const [w, setW] = useState<MyWithdrawal | null | undefined>(undefined)
  const [open, setOpen] = useState(false)
  const [reasonType, setReasonType] = useState('')
  const [reason, setReason] = useState('')
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => { fetchMyWithdrawal().then(setW, () => setW(null)) }, [])
  const after = async (next: MyWithdrawal | null, text: string) => {
    setW(next); setOpen(false); setMsg({ ok: true, text })
    setMe(await fetchMe().catch(() => null))
  }
  const run = (p: () => Promise<void>) => { setBusy(true); p().catch((e) => setMsg({ ok: false, text: e instanceof ApiError ? e.problems.join(' / ') : '처리하지 못했어요' })).finally(() => setBusy(false)) }
  if (w === undefined) return null
  return (
    <section className="my-withdrawal">
      <h2>회원 탈퇴</h2>
      {msg && <p className={msg.ok ? 'welcome' : 'form-error'}>{msg.text}</p>}
      {w?.status === 'HOLD' && <>
        <p><b>탈퇴 보류 중</b> · {w.requestedAt.slice(0, 10)} 신청</p>
        <p className="hint">진행 중인 일이 끝나야 탈퇴를 진행할 수 있어요: {w.holdReason}. 모두 끝나면 자동으로 7일 유예 기간이 시작돼요.</p>
      </>}
      {w?.status === 'GRACE' && <>
        <p><b>탈퇴 유예 중</b> · {w.graceEndAt?.slice(0, 16).replace('T', ' ')}에 탈퇴가 끝나요</p>
        <p className="hint">탈퇴가 끝나면 적립금·쿠폰은 사라지고, 쓴 리뷰의 내용·사진은 지워져요. 그 전에는 철회할 수 있어요.</p>
      </>}
      {w && <button type="button" className="btn-sub" disabled={busy} onClick={() => run(async () => { await cancelWithdrawal(); await after(null, '탈퇴를 철회했어요') })}>탈퇴 철회</button>}
      {!w && !open && <button type="button" className="btn-link" onClick={() => { setMsg(null); setOpen(true) }}>탈퇴 신청</button>}
      {!w && open && (
        <div className="claim-panel">
          <p className="hint small">신청하면 7일 유예 뒤 탈퇴돼요(그동안 철회 가능). 배송 중이거나 구매 확정 전 주문, 진행 중인 교환·반품·환불이 있으면 끝날 때까지 보류돼요. 신청한 뒤에는 새 주문을 할 수 없고, 이미 한 주문은 그대로 진행돼요.
            탈퇴하면 적립금·쿠폰은 사라지고 리뷰 내용·사진은 지워져요. 주문·결제 기록은 법에 따라 정해진 기간 보관해요(검증 필요).</p>
          <label className="claim-field">탈퇴 사유
            <select value={reasonType} onChange={(e) => setReasonType(e.target.value)}>
              <option value="">골라 주세요</option>{WITHDRAW_REASONS.map((r) => <option key={r.code} value={r.code}>{r.label}</option>)}
            </select>
          </label>
          <label className="claim-field">자세한 사유{reasonType === 'ETC' ? ' (필수)' : ' (선택)'}<input value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} /></label>
          <div className="row-buttons">
            <button type="button" className="btn-main" disabled={busy || !reasonType || (reasonType === 'ETC' && !reason.trim())} onClick={() => {
              if (!confirm('정말 탈퇴를 신청할까요?')) return
              run(async () => { const r = await requestWithdrawal(reasonType, reason.trim()); await after(r, r.status === 'HOLD' ? '탈퇴 신청이 보류됐어요(진행 중인 일이 있어요)' : '탈퇴를 신청했어요. 7일 뒤 탈퇴돼요') })
            }}>탈퇴 신청</button>
            <button type="button" className="btn-sub" onClick={() => setOpen(false)}>닫기</button>
          </div>
        </div>
      )}
    </section>
  )
}
