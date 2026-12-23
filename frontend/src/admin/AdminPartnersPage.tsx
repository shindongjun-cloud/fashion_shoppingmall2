import { useCallback, useEffect, useState } from 'react'
import { can } from '../api/admin'
import { Link, useOutletContext } from 'react-router'
import { ApiError } from '../api/auth'
import { PURCHASE_ORDER_ROLES, createPartner, fetchPartners, setPartnerActive, updatePartner, type PartnerForm, type PartnerRow } from '../api/purchase'
import { shortDt } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.problems.join(' / ') : fallback)
const EMPTY: PartnerForm = { name: '', businessNo: '', phone: '', email: '' }
/** 사업자등록번호 보기: 123-45-67890 */
const bizNo = (s: string | null) => (s && s.length === 10 ? `${s.slice(0, 3)}-${s.slice(3, 5)}-${s.slice(5)}` : s ?? '-')

// 거래처 관리: 발주 상대 공장·공급사. 지우지 않고 "거래 중지"만 해요(지난 발주가 가리켜서). 중지하면 새 발주·확정이 막혀요
export default function AdminPartnersPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = can(me, PURCHASE_ORDER_ROLES)
  const [rows, setRows] = useState<PartnerRow[] | null>(null)
  const [edit, setEdit] = useState<{ id: number | null; f: PartnerForm } | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const load = useCallback(() => { fetchPartners().then(setRows, (e) => setMsg({ ok: false, text: errText(e, '불러오지 못했어요') })) }, [])
  useEffect(load, [load])

  const save = () => {
    if (!edit) return
    const job = edit.id == null ? createPartner(edit.f).then(() => '거래처를 등록했어요') : updatePartner(edit.id, edit.f).then(() => '저장했어요')
    job.then((text) => { setMsg({ ok: true, text }); setEdit(null); load() }, (e) => setMsg({ ok: false, text: errText(e, '저장하지 못했어요') }))
  }
  const toggle = (r: PartnerRow) => {
    const stop = r.status === 'ACTIVE'
    if (stop && !confirm(`${r.name}과(와) 거래를 중지할까요? 새 발주를 만들거나 확정할 수 없게 돼요. 이미 확정한 발주의 입고는 받을 수 있어요.`)) return
    setPartnerActive(r.id, !stop).then(() => { setMsg({ ok: true, text: stop ? '거래를 중지했어요' : '거래를 다시 시작했어요' }); load() },
      (e) => setMsg({ ok: false, text: errText(e, '바꾸지 못했어요') }))
  }
  const field = (k: keyof PartnerForm) => ({
    value: edit?.f[k] ?? '',
    onChange: (e: React.ChangeEvent<HTMLInputElement>) => setEdit((x) => (x ? { ...x, f: { ...x.f, [k]: e.target.value } } : x)),
  })

  return (
    <section>
      <div className="title-row">
        <h1 className="admin-title">거래처 관리</h1>
        {canEdit && !edit && <button type="button" className="btn-dark" onClick={() => { setEdit({ id: null, f: EMPTY }); setMsg(null) }}>거래처 등록</button>}
      </div>
      <p className="admin-muted">발주서를 보내는 공장·공급사예요. 거래를 끝내면 지우지 않고 "거래 중지"로 바꿔요 (지난 발주 기록이 남아 있어서).</p>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      {edit && (
        <div className="form-card">
          <h2>{edit.id == null ? '거래처 등록' : '거래처 고치기'}</h2>
          <div className="form-grid">
            <label>거래처 이름 (필수)<input {...field('name')} maxLength={100} placeholder="예: 한올니트" /></label>
            <label>사업자등록번호<input {...field('businessNo')} inputMode="numeric" maxLength={12} placeholder="숫자 10자리 (해외 거래처는 비워요)" /></label>
            <label>대표 전화<input {...field('phone')} inputMode="tel" maxLength={20} placeholder="02-1234-5678" /></label>
            <label>발주서 받는 이메일<input {...field('email')} type="email" maxLength={200} placeholder="order@factory.example" /></label>
          </div>
          <div className="reason-dialog-actions">
            <button type="button" className="btn-dark" onClick={save}>{edit.id == null ? '등록' : '저장'}</button>
            <button type="button" className="btn-sub" onClick={() => setEdit(null)}>닫기</button>
          </div>
        </div>
      )}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>거래처</th><th>사업자등록번호</th><th>대표 전화</th><th>이메일</th><th>상태</th><th className="num">진행 중 발주</th><th className="num">전체 발주</th><th>등록일</th><th>처리</th></tr></thead>
          <tbody>
            {rows && rows.length === 0 && <tr><td colSpan={9} className="admin-empty">등록한 거래처가 없어요.</td></tr>}
            {rows?.map((r) => (
              <tr key={r.id}>
                <td><b>{r.name}</b></td>
                <td className="mono">{bizNo(r.businessNo)}</td>
                <td className="mono">{r.phone ?? '-'}</td>
                <td>{r.email ?? '-'}</td>
                <td><span className={`ship-status ${r.status === 'ACTIVE' ? 'policy-issuing' : 'policy-ended'}`}>{r.status === 'ACTIVE' ? '거래 중' : '거래 중지'}</span></td>
                <td className="num">{r.openOrders > 0 ? <Link to={`/admin/purchase-orders?keyword=${encodeURIComponent(r.name)}`}>{r.openOrders}</Link> : 0}</td>
                <td className="num">{r.totalOrders}</td>
                <td className="mono">{shortDt(r.createdAt).slice(0, 5)}</td>
                <td>{canEdit && <span className="row-actions">
                  <button type="button" className="btn-sub small" onClick={() => setEdit({ id: r.id, f: { name: r.name, businessNo: r.businessNo ?? '', phone: r.phone ?? '', email: r.email ?? '' } })}>고치기</button>
                  <button type="button" className="btn-link" onClick={() => toggle(r)}>{r.status === 'ACTIVE' ? '거래 중지' : '거래 재개'}</button>
                </span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}
