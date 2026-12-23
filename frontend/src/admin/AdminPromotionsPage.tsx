import { Fragment, useCallback, useEffect, useState } from 'react'
import { can } from '../api/admin'
import { useOutletContext } from 'react-router'
import { ApiError } from '../api/auth'
import {
  END_REASONS, PROMOTION_EDIT_ROLES, addPromotionProducts, createPromotion, fetchPromotion, fetchPromotions, promotionAction,
  removePromotionProduct, updatePromotion, type PromotionAction, type PromotionDetail, type PromotionForm, type PromotionRow,
} from '../api/benefit'
import { fetchCategories, formatPrice, type CategoryNode } from '../api/product'
import { shortDt } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.problems.join(' / ') : fallback)

/** datetime-local 입력값 (YYYY-MM-DDTHH:mm) */
const localInput = (d: Date) => new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 16)

const emptyForm = (): PromotionForm => {
  const start = new Date()
  start.setMinutes(0, 0, 0)
  start.setHours(start.getHours() + 1)
  const end = new Date(start.getTime() + 7 * 24 * 3600 * 1000)
  return { code: null, name: '', displayText: null, target: 'ALL', discountType: 'RATE', discountValue: 10, startAt: localInput(start), endAt: localInput(end) }
}

const STATE_CLASS: Record<string, string> = {
  '작성 중': 'policy-draft', '승인 대기': 'policy-paused', '예정': 'policy-draft', '진행 중': 'policy-issuing', '종료': 'policy-ended', '조기 종료': 'policy-ended', '취소': 'policy-ended',
}

// 할인 행사 (카페24 "할인 이벤트·기간 할인" 참고): 행사 목록 → 줄을 누르면 대상 상품·상태 처리.
// 흐름: 작성 중 → (50% 초과면 승인 요청 → 다른 관리자 승인) → 확정. 확정 뒤에는 조건을 못 고치고 조기 종료만 돼요
export default function AdminPromotionsPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = can(me, PROMOTION_EDIT_ROLES)
  const [rows, setRows] = useState<PromotionRow[]>([])
  const [open, setOpen] = useState<string | null>(null)
  const [creating, setCreating] = useState(false)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const load = useCallback(() => { fetchPromotions().then(setRows, (e) => setMsg({ ok: false, text: errText(e, '불러오지 못했어요') })) }, [])
  useEffect(load, [load])

  return (
    <section>
      <div className="title-row">
        <h1 className="admin-title">할인 행사</h1>
        {canEdit && !creating && <button type="button" className="btn-dark" onClick={() => setCreating(true)}>행사 만들기</button>}
      </div>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      {creating && <PromotionEditor onDone={(code) => {
        setCreating(false)
        if (code) { setMsg({ ok: true, text: `행사 ${code}를 만들었어요. 줄을 눌러 대상 상품을 더한 뒤 [확정]해요` }); load(); setOpen(code) }
      }} />}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>행사</th><th>할인</th><th>대상 고객</th><th>기간</th><th className="num">상품</th><th>상태</th><th>작성 · 승인</th></tr></thead>
          <tbody>
            {rows.length === 0 && <tr><td colSpan={7} className="admin-empty">만든 할인 행사가 없어요.</td></tr>}
            {rows.map((r) => (
              <Fragment key={r.code}>
                <tr className={open === r.code ? 'row-open' : ''} style={{ cursor: 'pointer' }} onClick={() => setOpen(open === r.code ? null : r.code)}>
                  <td><b>{r.name}</b><br /><small className="admin-muted mono">{r.code}</small>{r.displayText && <><br /><small className="admin-muted">{r.displayText}</small></>}</td>
                  <td>{r.discount}</td>
                  <td>{r.target}</td>
                  <td className="mono">{shortDt(r.startAt)}<br />~ {shortDt(r.endAt)}</td>
                  <td className="num">{r.products}</td>
                  <td><span className={`ship-status ${STATE_CLASS[r.state] ?? ''}`}>{r.state}</span></td>
                  <td>{r.createdBy ?? '-'}{r.approvedBy && <><br /><small className="admin-muted">승인 {r.approvedBy}</small></>}</td>
                </tr>
                {open === r.code && <tr className="work-row"><td colSpan={7}>
                  <PromotionPanel code={r.code} canEdit={canEdit} onChanged={(text) => { if (text) setMsg({ ok: true, text }); load() }} />
                </td></tr>}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
      <p className="admin-muted">
        판매가 = 정가 − 할인 (정률은 10원 미만 버림). 같은 상품에 기간이 겹치는 확정 행사는 1개만 걸 수 있어요.
        "회원만" 행사는 로그인한 회원에게만 할인 가격이 보여요. 할인 행사 상품에는 "할인 상품에도 사용"으로 만든 쿠폰만 쓸 수 있어요.
      </p>
    </section>
  )
}

function PromotionEditor({ initial, code, onDone }: { initial?: PromotionForm; code?: string; onDone: (code: string | null) => void }) {
  const [f, setF] = useState<PromotionForm>(initial ?? emptyForm())
  const [err, setErr] = useState<string | null>(null)
  const set = (p: Partial<PromotionForm>) => setF({ ...f, ...p })
  const submit = () => {
    const form = { ...f, code: f.code?.trim() || null, displayText: f.displayText?.trim() || null }
    const done = code ? updatePromotion(code, form).then(() => code) : createPromotion(form).then((r) => r.code)
    done.then(onDone, (e) => setErr(errText(e, '저장하지 못했어요')))
  }
  return (
    <div className="form-card">
      <h2>{code ? '행사 고치기' : '행사 만들기'} <small className="admin-muted">만들면 "작성 중" · 정률 50%를 넘으면 다른 관리자의 승인이 필요해요</small></h2>
      <div className="form-grid">
        <label>행사 이름 (고객에게 보여요)<input value={f.name} onChange={(e) => set({ name: e.target.value })} placeholder="예: 블랙프라이데이 30%" /></label>
        {!code && <label>행사 코드 (비우면 자동)<input value={f.code ?? ''} onChange={(e) => set({ code: e.target.value.toUpperCase() })} placeholder="예: BF-2026" /></label>}
        <label>대상 고객<select value={f.target} onChange={(e) => set({ target: e.target.value as PromotionForm['target'] })}>
          <option value="ALL">전체 (비회원 포함)</option><option value="MEMBER">회원만</option></select></label>
        <label>할인 방식<select value={f.discountType} onChange={(e) => set({ discountType: e.target.value as PromotionForm['discountType'] })}>
          <option value="RATE">정률 (%)</option><option value="AMOUNT">정액 (원)</option></select></label>
        <label>{f.discountType === 'RATE' ? '할인율 (1~90%)' : '할인 금액 (원, 10원 단위)'}
          <input type="number" value={f.discountValue ?? ''} onChange={(e) => set({ discountValue: e.target.value ? Number(e.target.value) : null })} /></label>
        <label>기간
          <span className="inline-fields">
            <input type="datetime-local" value={f.startAt.slice(0, 16)} onChange={(e) => set({ startAt: e.target.value })} />
            ~
            <input type="datetime-local" value={f.endAt.slice(0, 16)} onChange={(e) => set({ endAt: e.target.value })} />
          </span>
        </label>
        <label>고객 안내 문구 (선택)<input value={f.displayText ?? ''} onChange={(e) => set({ displayText: e.target.value })} placeholder="예: 블랙프라이데이 최대 30%" /></label>
      </div>
      {err && <p className="form-error">{err}</p>}
      <div className="reason-dialog-actions">
        <button type="button" className="btn-dark" onClick={submit}>{code ? '저장' : '만들기'}</button>
        <button type="button" className="btn-sub" onClick={() => onDone(null)}>닫기</button>
      </div>
    </div>
  )
}

function PromotionPanel({ code, canEdit, onChanged }: { code: string; canEdit: boolean; onChanged: (text?: string) => void }) {
  const [d, setD] = useState<PromotionDetail | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [editing, setEditing] = useState(false)
  const [codes, setCodes] = useState('')
  const [category, setCategory] = useState('')
  const [categories, setCategories] = useState<CategoryNode[]>([])
  const [ending, setEnding] = useState(false)
  const [endType, setEndType] = useState('ETC')
  const [endReason, setEndReason] = useState('')
  const load = useCallback(() => { fetchPromotion(code).then(setD, (e) => setMsg({ ok: false, text: errText(e, '불러오지 못했어요') })) }, [code])
  useEffect(load, [load])
  useEffect(() => { fetchCategories().then(setCategories, () => setCategories([])) }, [])
  if (!d) return <div className="work-panel">{msg ? <p className="work-note bad">{msg.text}</p> : '불러오는 중…'}</div>

  const p = d.promotion
  const draft = p.status === 'DRAFT'
  const live = p.status === 'CONFIRMED' && p.state !== '종료'
  const fail = (e: unknown) => setMsg({ ok: false, text: errText(e, '실패했어요') })
  const done = (text: string) => { setMsg({ ok: true, text }); load(); onChanged() }
  const act = (action: PromotionAction, ok: string, reasonType?: string, reason?: string) =>
    promotionAction(code, action, reasonType, reason).then((r) => {
      const extra = r.canceledOrders || r.skippedOrders
        ? ` · 결제 대기 주문 ${r.canceledOrders}건 취소${r.skippedOrders ? `, 결제 확인 중이라 못 한 ${r.skippedOrders}건은 결제 확인 화면에서 처리해 주세요` : ''}` : ''
      setEnding(false)
      done(ok + extra)
    }, fail)
  const add = () => {
    const list = codes.split(/[,\s]+/).map((c) => c.trim()).filter(Boolean)
    const body = category ? { categoryCode: category } : { productCodes: list }
    addPromotionProducts(code, body).then((r) => {
      setCodes(''); setCategory('')
      done(`${r.added}개를 더했어요${r.skipped.length ? ` · 건너뜀: ${r.skipped.join(', ')}` : ''}`)
    }, fail)
  }
  const remove = (productCode: string) => {
    if (!draft && !confirm('확정한 행사에서 빼면 "제외"로 남고, 이제부터 이 상품은 정가로 팔려요. 뺄까요?')) return
    removePromotionProduct(code, productCode).then(() => done(draft ? '뺐어요' : '제외했어요'), fail)
  }
  const form: PromotionForm = {
    code: null, name: p.name, displayText: p.displayText, target: d.targetCustomerType as PromotionForm['target'],
    discountType: d.discountType as PromotionForm['discountType'], discountValue: d.discountValue, startAt: p.startAt, endAt: p.endAt,
  }

  return (
    <div className="work-panel">
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      {editing && <PromotionEditor initial={form} code={code} onDone={(c) => { setEditing(false); if (c) done('저장했어요') }} />}
      {canEdit && (
        <div className="row-actions" style={{ marginBottom: 12 }}>
          {draft && <button type="button" className="btn-sub small" onClick={() => setEditing(true)}>조건 고치기</button>}
          {draft && !d.needsApproval && <button type="button" className="btn-dark small" onClick={() => { if (confirm('확정하면 할인율·기간·대상 고객을 고칠 수 없어요. 확정할까요?')) void act('CONFIRM', '확정했어요') }}>확정</button>}
          {draft && d.needsApproval && <button type="button" className="btn-dark small" onClick={() => void act('SUBMIT', '승인을 요청했어요. 다른 관리자가 승인하면 확정돼요')}>승인 요청</button>}
          {p.status === 'PENDING_APPROVAL' && <>
            <button type="button" className="btn-dark small" onClick={() => void act('APPROVE', '승인해서 확정했어요')}>승인 (확정)</button>
            <button type="button" className="btn-sub small" onClick={() => void act('REJECT', '반려했어요 (작성 중으로 돌아감)')}>반려</button>
          </>}
          {(draft || p.status === 'PENDING_APPROVAL' || p.state === '예정') &&
            <button type="button" className="btn-link" onClick={() => { if (confirm('행사를 취소할까요? 되돌릴 수 없어요.')) void act('CANCEL', '취소했어요') }}>행사 취소</button>}
          {p.state === '진행 중' && !ending && <button type="button" className="btn-sub small" onClick={() => setEnding(true)}>조기 종료</button>}
        </div>
      )}
      {ending && (
        <div className="pack-form">
          <select value={endType} onChange={(e) => setEndType(e.target.value)}>{END_REASONS.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}</select>
          <input value={endReason} onChange={(e) => setEndReason(e.target.value)} placeholder="조기 종료 사유 (필수)" style={{ minWidth: 260 }} />
          <button type="button" className="btn-dark" disabled={!endReason.trim()} onClick={() => void act('END', '조기 종료했어요', endType, endReason.trim())}>조기 종료</button>
          <button type="button" className="btn-link" onClick={() => setEnding(false)}>닫기</button>
        </div>
      )}
      <p className="admin-muted">
        {d.discountType === 'RATE' ? `정률 ${d.discountValue}%` : `정액 ${formatPrice(d.discountValue)}`} · {p.target}
        {d.needsApproval && ' · 50% 초과라 승인 필요'} · 이 행사 가격으로 주문된 상품 {d.orderItems}개
        {d.endReason && <> · 조기 종료 사유: {d.endReason}</>}
      </p>
      {canEdit && (draft || live) && (
        <div className="pack-form">
          <select value={category} onChange={(e) => setCategory(e.target.value)}>
            <option value="">상품 번호로 더하기</option>
            {categories.map((c) => <Fragment key={c.code}>
              <option value={c.code}>{c.name} 전체</option>
              {c.children.map((k) => <option key={k.code} value={k.code}>└ {k.name}</option>)}
            </Fragment>)}
          </select>
          {!category && <input value={codes} onChange={(e) => setCodes(e.target.value)} placeholder="상품 번호 (쉼표로 여러 개, 상품 화면에서 확인)" style={{ minWidth: 280 }} />}
          <button type="button" className="btn-dark" disabled={!category && !codes.trim()} onClick={add}>{category ? '분류 상품 모두 더하기' : '더하기'}</button>
        </div>
      )}
      <table className="pick-table">
        <thead><tr><th>상품</th><th>분류</th><th className="num">정가</th><th className="num">행사가</th><th>상태</th><th>더한 방법</th><th /></tr></thead>
        <tbody>
          {d.products.length === 0 && <tr><td colSpan={7} className="admin-muted">대상 상품이 없어요. 위에서 더해 주세요.</td></tr>}
          {d.products.map((r) => (
            <tr key={r.productCode} className={r.status === 'EXCLUDED' ? 'admin-muted' : ''}>
              <td>{r.productName} <small className="admin-muted mono">{r.productCode}</small></td>
              <td>{r.categoryName}</td>
              <td className="num">{r.listPrice === null ? '-' : formatPrice(r.listPrice)}</td>
              <td className="num">{r.salePrice === null ? '-' : <b>{formatPrice(r.salePrice)}</b>}</td>
              <td>{r.status === 'APPLIED' ? '적용' : `제외 ${r.excludedAt ? shortDt(r.excludedAt) : ''}`}</td>
              <td>{r.addSource === 'BULK_CONDITION' ? '분류 일괄' : '직접'}</td>
              <td>{canEdit && r.status === 'APPLIED' && (draft || live) &&
                <button type="button" className="btn-link" onClick={() => remove(r.productCode)}>{draft ? '빼기' : '제외'}</button>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
