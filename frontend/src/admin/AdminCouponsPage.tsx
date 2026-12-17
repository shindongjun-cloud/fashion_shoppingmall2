import { Fragment, useCallback, useEffect, useState } from 'react'
import { useOutletContext } from 'react-router'
import { ApiError } from '../api/auth'
import {
  COUPON_EDIT_ROLES, COUPON_ISSUE_ROLES, COUPON_STATUS_LABEL, POLICY_STATUS_LABEL, PURPOSES, createPolicy, fetchIssues, fetchPolicies,
  issueCoupon, revokeCoupon, setPolicyStatus, type IssueRow, type PolicyForm, type PolicyRow,
} from '../api/benefit'
import { shortDt } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const EMPTY: PolicyForm = {
  name: '', purpose: 'COMPENSATION', discountType: 'AMOUNT', discountValue: 3000, maxDiscount: null, minOrder: 0, firstPurchaseOnly: false,
  validDays: 30, validFrom: null, validTo: null, targets: [], displayText: null, kind: 'ORDER', saleItemAllowed: false,
}

const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.problems.join(' / ') : fallback)

// 쿠폰 관리 (카페24 "쿠폰 만들기·쿠폰 관리" 참고): 정책 목록 → 줄을 누르면 발급 내역·직접 발급. 발급을 시작하면 조건은 못 고쳐요
export default function AdminCouponsPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = !!me && COUPON_EDIT_ROLES.includes(me.roleCode)
  const canIssue = !!me && COUPON_ISSUE_ROLES.includes(me.roleCode)
  const [rows, setRows] = useState<PolicyRow[]>([])
  const [open, setOpen] = useState<string | null>(null)
  const [creating, setCreating] = useState(false)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const load = useCallback(() => { fetchPolicies().then(setRows, (e) => setMsg({ ok: false, text: errText(e, '불러오지 못했어요') })) }, [])
  useEffect(load, [load])
  const act = (p: Promise<unknown>, ok: string) => p.then(() => { setMsg({ ok: true, text: ok }); load() }, (e) => setMsg({ ok: false, text: errText(e, '실패했어요') }))

  return (
    <section>
      <div className="title-row">
        <h1 className="admin-title">쿠폰 관리</h1>
        {canEdit && !creating && <button type="button" className="btn-dark" onClick={() => setCreating(true)}>쿠폰 만들기</button>}
      </div>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      {creating && <PolicyCreate onDone={(code) => { setCreating(false); if (code) { setMsg({ ok: true, text: `쿠폰 ${code}을 만들었어요. [발급 시작]을 눌러야 쓸 수 있어요` }); load() } }} />}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>쿠폰</th><th>용도</th><th>할인 조건</th><th>대상</th><th>유효기간</th><th>상태</th><th className="num">발급 / 사용 가능 / 사용</th><th /></tr></thead>
          <tbody>
            {rows.length === 0 && <tr><td colSpan={8} className="admin-empty">만든 쿠폰이 없어요.</td></tr>}
            {rows.map((r) => (
              <Fragment key={r.code}>
                <tr className={open === r.code ? 'row-open' : ''} style={{ cursor: 'pointer' }} onClick={() => setOpen(open === r.code ? null : r.code)}>
                  <td><b>{r.name}</b><br /><small className="admin-muted mono">{r.code}</small></td>
                  <td>{r.purpose}</td>
                  <td>{r.condition}</td>
                  <td>{r.target}</td>
                  <td>{r.validity}</td>
                  <td><span className={`ship-status policy-${r.status.toLowerCase()}`}>{POLICY_STATUS_LABEL[r.status]}</span></td>
                  <td className="num">{r.issued} / {r.available} / {r.used}</td>
                  <td onClick={(e) => e.stopPropagation()}>{canEdit && <span className="row-actions">
                    {(r.status === 'DRAFT' || r.status === 'PAUSED') && <button type="button" className="btn-dark small" onClick={() => void act(setPolicyStatus(r.code, 'START'), '발급을 시작했어요')}>발급 시작</button>}
                    {r.status === 'ISSUING' && <button type="button" className="btn-sub small" onClick={() => void act(setPolicyStatus(r.code, 'PAUSE'), '발급을 멈췄어요')}>일시 중지</button>}
                    {r.status !== 'ENDED' && <button type="button" className="btn-link" onClick={() => { if (confirm('종료하면 다시 열 수 없어요. 이미 받은 쿠폰은 기간까지 쓸 수 있어요.')) void act(setPolicyStatus(r.code, 'END'), '종료했어요') }}>종료</button>}
                  </span>}</td>
                </tr>
                {open === r.code && <tr className="work-row"><td colSpan={8}><IssuePanel policy={r} canIssue={canIssue} onChanged={load} /></td></tr>}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
      <p className="admin-muted">가입 쿠폰은 발급 중일 때 새로 가입한 회원에게 자동으로 1장 나가요(최근 탈퇴 후 재가입은 제외). 보상·생일·정기 쿠폰은 회원 번호로 직접 줘요.</p>
    </section>
  )
}

function PolicyCreate({ onDone }: { onDone: (code: string | null) => void }) {
  const [f, setF] = useState<PolicyForm>(EMPTY)
  const [fixed, setFixed] = useState(false)
  const [targetType, setTargetType] = useState('')
  const [targetKeys, setTargetKeys] = useState('')
  const [err, setErr] = useState<string | null>(null)
  const set = (p: Partial<PolicyForm>) => setF({ ...f, ...p })
  const submit = () => {
    const keys = targetKeys.split(/[,\s]+/).map((k) => k.trim()).filter(Boolean)
    const form: PolicyForm = {
      ...f, validDays: fixed ? null : f.validDays, validFrom: fixed ? f.validFrom : null, validTo: fixed ? f.validTo : null,
      maxDiscount: f.discountType === 'RATE' ? f.maxDiscount : null,
      discountValue: f.discountType === 'FREE_SHIPPING' ? null : f.discountValue,
      targets: targetType ? keys.map((k) => ({ exclude: false, type: targetType, key: k, includeChildren: targetType === 'CATEGORY' })) : [],
    }
    createPolicy(form).then((r) => onDone(r.code), (e) => setErr(errText(e, '만들지 못했어요')))
  }
  return (
    <div className="form-card">
      <h2>쿠폰 만들기 <small className="admin-muted">만들면 "작성 중" · 주문마다 주문 쿠폰 1장 + 배송비 쿠폰 1장</small></h2>
      <div className="form-grid">
        <label>쿠폰 이름<input value={f.name} onChange={(e) => set({ name: e.target.value })} placeholder="예: 배송 지연 보상 3,000원" /></label>
        <label>용도<select value={f.purpose} onChange={(e) => set({ purpose: e.target.value })}>{PURPOSES.map((p) => <option key={p.value} value={p.value}>{p.label}</option>)}</select></label>
        <label>종류<select value={f.kind} onChange={(e) => set({ kind: e.target.value, discountType: e.target.value === 'SHIPPING' ? 'FREE_SHIPPING' : 'AMOUNT' })}>
          <option value="ORDER">주문 쿠폰 (상품 금액 할인)</option><option value="SHIPPING">배송비 쿠폰 (기본 배송비 할인)</option></select></label>
        <label>할인 방식<select value={f.discountType} onChange={(e) => set({ discountType: e.target.value })}>
          {f.kind === 'SHIPPING' ? <><option value="FREE_SHIPPING">배송비 무료</option><option value="AMOUNT">정액 (원)</option></>
            : <><option value="AMOUNT">정액 (원)</option><option value="RATE">정률 (%)</option></>}</select></label>
        {f.discountType !== 'FREE_SHIPPING' && <label>{f.discountType === 'RATE' ? '할인율 (%)' : '할인 금액 (원, 10원 단위)'}<input type="number" value={f.discountValue ?? ''} onChange={(e) => set({ discountValue: e.target.value ? Number(e.target.value) : null })} /></label>}
        {f.discountType === 'RATE' && <label>최대 할인 금액 (원)<input type="number" value={f.maxDiscount ?? ''} onChange={(e) => set({ maxDiscount: e.target.value ? Number(e.target.value) : null })} /></label>}
        <label>최소 주문 금액 (대상 상품 합계)<input type="number" value={f.minOrder} onChange={(e) => set({ minOrder: Number(e.target.value) || 0 })} /></label>
        <label>유효기간
          <span className="inline-fields">
            <select value={fixed ? 'FIXED' : 'DAYS'} onChange={(e) => setFixed(e.target.value === 'FIXED')}><option value="DAYS">발급일부터</option><option value="FIXED">고정 기간</option></select>
            {fixed ? <>
              <input type="date" value={f.validFrom ?? ''} onChange={(e) => set({ validFrom: e.target.value || null })} />
              <input type="date" value={f.validTo ?? ''} onChange={(e) => set({ validTo: e.target.value || null })} />
            </> : <><input type="number" value={f.validDays ?? ''} onChange={(e) => set({ validDays: e.target.value ? Number(e.target.value) : null })} />일</>}
          </span>
        </label>
        <label>대상 상품
          <span className="inline-fields">
            <select value={targetType} onChange={(e) => setTargetType(e.target.value)}>
              <option value="">전체 상품</option><option value="CATEGORY">분류 코드 (하위 포함)</option><option value="PRODUCT">상품 코드</option><option value="SEASON">시즌 (2026SS)</option>
            </select>
            {targetType && <input value={targetKeys} onChange={(e) => setTargetKeys(e.target.value)} placeholder="쉼표로 여러 개" />}
          </span>
        </label>
        {f.kind === 'ORDER' && <label className="check-line"><input type="checkbox" checked={f.saleItemAllowed} onChange={(e) => set({ saleItemAllowed: e.target.checked })} /> 할인 행사 상품에도 사용 (끄면 행사 상품은 쿠폰 대상에서 빠져요)</label>}
        <label className="check-line"><input type="checkbox" checked={f.firstPurchaseOnly} onChange={(e) => set({ firstPurchaseOnly: e.target.checked })} /> 첫 구매 고객만</label>
      </div>
      {err && <p className="form-error">{err}</p>}
      <div className="reason-dialog-actions">
        <button type="button" className="btn-dark" onClick={submit}>만들기</button>
        <button type="button" className="btn-sub" onClick={() => onDone(null)}>닫기</button>
      </div>
    </div>
  )
}

function IssuePanel({ policy, canIssue, onChanged }: { policy: PolicyRow; canIssue: boolean; onChanged: () => void }) {
  const [rows, setRows] = useState<IssueRow[]>([])
  const [members, setMembers] = useState('')
  const [reason, setReason] = useState('')
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const load = useCallback(() => { fetchIssues(policy.code).then(setRows, () => setRows([])) }, [policy.code])
  useEffect(load, [load])
  const issue = () => {
    const ids = members.split(/[,\s]+/).map((x) => Number(x)).filter((x) => Number.isInteger(x) && x > 0)
    issueCoupon(policy.code, ids, reason.trim()).then((r) => {
      setMsg({ ok: true, text: `${r.issued}명에게 발급했어요${r.skipped.length ? ` · 건너뜀: ${r.skipped.join(', ')}` : ''}` })
      setMembers(''); load(); onChanged()
    }, (e) => setMsg({ ok: false, text: errText(e, '발급하지 못했어요') }))
  }
  const revoke = (id: number) => {
    const why = prompt('회수 사유')
    if (!why) return
    revokeCoupon(id, why).then(() => { setMsg({ ok: true, text: '회수했어요' }); load(); onChanged() }, (e) => setMsg({ ok: false, text: errText(e, '회수하지 못했어요') }))
  }
  return (
    <div className="work-panel">
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      {canIssue && policy.status === 'ISSUING' && (
        <div className="pack-form">
          <input value={members} onChange={(e) => setMembers(e.target.value)} placeholder="회원 번호 (쉼표로 여러 명, 회원 관리에서 확인)" style={{ minWidth: 260 }} />
          <input value={reason} onChange={(e) => setReason(e.target.value)} placeholder="발급 사유 (필수)" />
          <button type="button" className="btn-dark" disabled={!members.trim() || !reason.trim()} onClick={issue}>발급</button>
        </div>
      )}
      <table className="pick-table">
        <thead><tr><th>회원</th><th>경로</th><th>상태</th><th>발급</th><th>만료</th><th>사유 / 사용 주문</th><th /></tr></thead>
        <tbody>
          {rows.length === 0 && <tr><td colSpan={7} className="admin-muted">발급한 쿠폰이 없어요.</td></tr>}
          {rows.map((r) => (
            <tr key={r.couponIssueId}>
              <td>{r.memberName ?? '-'} <small className="admin-muted">#{r.memberId}</small></td>
              <td>{r.channel}</td>
              <td>{COUPON_STATUS_LABEL[r.status] ?? r.status}</td>
              <td className="mono">{shortDt(r.issuedAt)}</td>
              <td className="mono">{r.expiresAt.slice(0, 10)}</td>
              <td>{r.reason}{r.orderNo && <small className="admin-muted mono"> · {r.orderNo}</small>}</td>
              <td>{canIssue && r.status === 'AVAILABLE' && <button type="button" className="btn-link" onClick={() => revoke(r.couponIssueId)}>회수</button>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
