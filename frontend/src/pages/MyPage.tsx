import { useEffect, useState } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router'
import { useAuth } from '../auth/AuthContext'
import { COUPON_STATUS_LABEL, fetchMyBenefits, type MyBenefits } from '../api/benefit'
import { ApiError, fetchMe } from '../api/auth'
import { AccountBox, AddressBox, AgentGrantsBox } from './MyAccountSections'
import { WITHDRAW_REASONS, cancelWithdrawal, fetchMyWithdrawal, requestWithdrawal, type MyWithdrawal } from '../api/withdrawal'

// 내 정보: 개인정보는 가린 값만 보여 줘요 (전체 값은 서버도 화면에 보내지 않아요)
export default function MyPage() {
  const { me, signOut } = useAuth()
  const location = useLocation()
  const navigate = useNavigate()
  const [busy, setBusy] = useState(false)
  const welcome = (location.state as { welcome?: boolean } | null)?.welcome

  if (me === undefined) return <p className="empty">확인 중…</p>
  if (me === null) return <Navigate to="/login?next=/my" replace />

  const out = async () => {
    setBusy(true)
    try {
      navigate('/', { replace: true })   // 먼저 화면을 옮기고 로그아웃 (내 정보 화면이 로그인 화면으로 잠깐 바뀌지 않게)
      await signOut()
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="auth-box wide">
      <h1>내 정보</h1>
      {welcome && <p className="welcome">가입을 환영해요! 바로 로그인됐어요.</p>}
      <table className="info">
        <tbody>
          <tr><th>이름</th><td>{me.nameMasked}</td></tr>
          <tr><th>아이디</th><td>{me.loginId ?? '(소셜 로그인)'}</td></tr>
          <tr><th>이메일</th><td>{me.emailMasked}</td></tr>
          <tr><th>휴대폰</th><td>{me.phoneMasked}</td></tr>
          <tr><th>가입일</th><td>{me.joinedAt.slice(0, 10)}</td></tr>
          <tr><th>마케팅 수신</th><td>{me.marketingAgreed ? '동의' : '동의 안 함'}</td></tr>
        </tbody>
      </table>
      <p className="field-info">개인정보는 일부를 가려서 보여 줘요.</p>
      <AccountBox />
      <MyBenefitsBox />
      <AddressBox />
      <AgentGrantsBox />
      <WithdrawalBox />
      <button type="button" className="btn-sub" onClick={out} disabled={busy}>로그아웃</button>
    </div>
  )
}

// 회원 탈퇴: 진행 중인 주문·환불이 있으면 "보류"(끝나면 자동으로 유예 7일), 없으면 바로 유예 7일. 그동안 철회할 수 있어요
function WithdrawalBox() {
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

// 내 적립금·쿠폰: 보유·적립 예정·30일 안 소멸 예정, 쿠폰, 최근 적립금 내역
function MyBenefitsBox() {
  const [b, setB] = useState<MyBenefits | null>(null)
  useEffect(() => { fetchMyBenefits().then(setB, () => {}) }, [])
  if (!b) return null
  return (
    <section className="my-benefits">
      <h2>적립금 · 쿠폰 <Link to="/my/reviews" className="small-link">리뷰 쓰기 · 내 리뷰 →</Link></h2>
      <div className="benefit-summary">
        <div><span>보유 적립금</span><strong>{b.balance.toLocaleString()}P</strong></div>
        <div><span>적립 예정</span><strong>{b.pending.toLocaleString()}P</strong><small>구매 확정 때 적립</small></div>
        <div><span>30일 안 소멸 예정</span><strong>{b.expiringSoon.toLocaleString()}P</strong></div>
      </div>
      <h3>쿠폰 ({b.coupons.filter((c) => c.status === 'AVAILABLE').length}장 사용 가능)</h3>
      {b.coupons.length === 0 ? <p className="hint">받은 쿠폰이 없어요.</p> : (
        <ul className="coupon-list">
          {b.coupons.map((c) => (
            <li key={c.couponIssueId} className={c.status === 'AVAILABLE' ? '' : 'off'}>
              <strong>{c.name}</strong><span>{c.condition}</span>
              <small>{COUPON_STATUS_LABEL[c.status] ?? c.status} · {c.expiresAt.slice(0, 10)}까지</small>
            </li>
          ))}
        </ul>
      )}
      <h3>적립금 내역</h3>
      {b.ledger.length === 0 ? <p className="hint">아직 내역이 없어요.</p> : (
        <table className="info"><tbody>
          {b.ledger.map((l, i) => (
            <tr key={i}><td>{l.at.slice(0, 10)}</td><td>{l.type}{l.orderNo && <small> · {l.orderNo}</small>}</td>
              <td className={l.change < 0 ? 'minus' : 'plus'}>{l.change > 0 ? '+' : ''}{l.change.toLocaleString()}P</td><td>{l.balanceAfter.toLocaleString()}P</td></tr>
          ))}
        </tbody></table>
      )}
      <p className="field-info">적립금은 1,000P 이상일 때 10P 단위로 쓸 수 있어요. 구매 적립은 확정일부터 12개월, 그 밖의 적립은 6개월 동안 쓸 수 있어요.</p>
    </section>
  )
}
