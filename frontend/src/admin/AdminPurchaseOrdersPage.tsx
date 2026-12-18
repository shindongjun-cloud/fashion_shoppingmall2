import { Fragment, useCallback, useEffect, useState } from 'react'
import { Link, useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import {
  PO_ITEM_STATUS, PO_STATUS, PURCHASE_ORDER_ROLES, PURCHASE_RECEIVE_ROLES, cancelPurchaseOrder, changeExpectedDate, closePurchaseOrder,
  confirmPurchaseOrder, fetchPurchaseOrder, fetchPurchaseOrders, receivePurchaseOrder, type PoDetail, type PoRow, type PoStatus,
} from '../api/purchase'
import { daysAgo, monthsAgo, shortDt } from './orderQuery'
import { ListHead, PeriodField, SearchBox, SearchRow } from './searchUi'
import type { AdminCtx } from './useAdmin'

const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.problems.join(' / ') : fallback)
const won = (n: number) => `${n.toLocaleString('ko-KR')}원`
const TABS: (PoStatus | 'ALL')[] = ['ALL', 'DRAFT', 'CONFIRMED', 'PARTIAL_RECEIVED', 'RECEIVED', 'CLOSED', 'CANCELED']
const STATUS_CLASS: Record<PoStatus, string> = {
  DRAFT: 'policy-draft', CONFIRMED: '', PARTIAL_RECEIVED: 'policy-paused', RECEIVED: 'policy-issuing', CLOSED: 'policy-ended', CANCELED: 'policy-ended',
}

// 발주 관리: 거래처에 보낸 발주서 → 확정 → 들어온 만큼 입고(정상·불량) → 부분 입고·입고 완료(자동). 잔량을 안 받으면 마감, 하나도 안 왔으면 취소
export default function AdminPurchaseOrdersPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canOrder = !!me && PURCHASE_ORDER_ROLES.includes(me.roleCode)
  const canReceive = !!me && PURCHASE_RECEIVE_ROLES.includes(me.roleCode)
  const [params, setParams] = useSearchParams()
  const status = params.get('status') ?? 'ALL'
  const [from, setFrom] = useState(params.get('from') ?? monthsAgo(3))
  const [to, setTo] = useState(params.get('to') ?? daysAgo(0))
  const [keyword, setKeyword] = useState(params.get('keyword') ?? '')
  const [rows, setRows] = useState<PoRow[] | null>(null)
  const [all, setAll] = useState<PoRow[]>([])
  const [open, setOpen] = useState<string | null>(params.get('open'))
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const key = params.toString()

  const load = useCallback(() => {
    const p = new URLSearchParams(key)
    const q = { from: p.get('from') ?? monthsAgo(3), to: p.get('to') ?? daysAgo(0), keyword: p.get('keyword') ?? '' }
    fetchPurchaseOrders(q).then((list) => {
      setAll(list)
      const st = p.get('status') ?? 'ALL'
      setRows(st === 'ALL' ? list : list.filter((r) => r.status === st))
    }, (e) => setMsg({ ok: false, text: errText(e, '불러오지 못했어요') }))
  }, [key])
  useEffect(load, [load])

  const set = (next: Record<string, string>) => {
    const p = new URLSearchParams(params)
    for (const [k, v] of Object.entries(next)) if (!v || (k === 'status' && v === 'ALL')) p.delete(k); else p.set(k, v)
    p.delete('open')
    setParams(p)
    setOpen(null)
  }
  const count = (s: PoStatus | 'ALL') => (s === 'ALL' ? all.length : all.filter((r) => r.status === s).length)

  return (
    <section>
      <div className="title-row">
        <h1 className="admin-title">발주 관리</h1>
        {canOrder && <Link to="/admin/purchase-orders/new" className="btn-dark">발주서 만들기</Link>}
      </div>
      <p className="admin-muted">작성 중 → 발주 확정(거래처 확인) → 입고(들어온 만큼, 정상·불량) → 부분 입고 / 입고 완료는 자동으로 바뀌어요. 덜 온 잔량을 더 받지 않으면 마감(사유 필수), 하나도 안 왔으면 취소해요.</p>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      <SearchBox onSearch={() => set({ from, to, keyword: keyword.trim() })}
                 onReset={() => { setFrom(monthsAgo(3)); setTo(daysAgo(0)); setKeyword(''); setParams(new URLSearchParams()) }}>
        <SearchRow label="기간 (만든 날)"><PeriodField from={from} to={to} onChange={(f, t) => { setFrom(f); setTo(t) }} /></SearchRow>
        <SearchRow label="검색어"><input value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder="발주번호 · 거래처 이름" style={{ minWidth: 260 }} /></SearchRow>
      </SearchBox>
      <div className="order-tabs" role="tablist">
        {TABS.map((t) => (
          <button key={t} type="button" className={status === t ? 'on' : ''} onClick={() => set({ status: t })}>
            {t === 'ALL' ? '전체' : PO_STATUS[t]} <b>{count(t)}</b>
          </button>
        ))}
      </div>
      <ListHead total={rows?.length ?? null} />
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr>
            <th>발주번호</th><th>거래처</th><th>상태</th><th>발주 일자</th><th className="num">품목</th><th className="num">발주 수량</th>
            <th className="num">입고 누계</th><th className="num">발주 금액</th><th>다음 입고 예정</th><th>작성</th>
          </tr></thead>
          <tbody>
            {rows && rows.length === 0 && <tr><td colSpan={10} className="admin-empty">해당하는 발주가 없어요.</td></tr>}
            {rows?.map((r) => (
              <Fragment key={r.no}>
                <tr className={open === r.no ? 'row-open' : ''} style={{ cursor: 'pointer' }} onClick={() => setOpen(open === r.no ? null : r.no)}>
                  <td className="mono"><b>{r.no}</b></td>
                  <td>{r.partnerName}</td>
                  <td><span className={`ship-status ${STATUS_CLASS[r.status]}`}>{PO_STATUS[r.status]}</span></td>
                  <td className="mono">{r.status === 'DRAFT' ? '-' : r.orderedDate}</td>
                  <td className="num">{r.itemCount}</td>
                  <td className="num">{r.orderQty}</td>
                  <td className="num">{r.receivedQty}</td>
                  <td className="num">{won(r.amount)}</td>
                  <td className="mono">{r.nextExpected ?? '-'}</td>
                  <td>{r.createdBy ?? '-'}<br /><small className="admin-muted">{shortDt(r.createdAt)}</small></td>
                </tr>
                {open === r.no && <tr className="work-row"><td colSpan={10}>
                  <PurchaseOrderPanel no={r.no} canOrder={canOrder} canReceive={canReceive}
                                      onChanged={(text) => { setMsg({ ok: true, text }); load() }} />
                </td></tr>}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

function PurchaseOrderPanel({ no, canOrder, canReceive, onChanged }: { no: string; canOrder: boolean; canReceive: boolean; onChanged: (text: string) => void }) {
  const [d, setD] = useState<PoDetail | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [qty, setQty] = useState<Record<number, { normal: string; defect: string }>>({})
  const [invoice, setInvoice] = useState('')
  const [memo, setMemo] = useState('')
  const [closing, setClosing] = useState(false)
  const [reason, setReason] = useState('')
  const [dateEdit, setDateEdit] = useState<{ seq: number; date: string; reason: string } | null>(null)
  const load = useCallback(() => { fetchPurchaseOrder(no).then(setD, (e) => setMsg({ ok: false, text: errText(e, '불러오지 못했어요') })) }, [no])
  useEffect(load, [load])
  if (!d) return <div className="work-panel">{msg ? <p className="work-note bad">{msg.text}</p> : '불러오는 중…'}</div>

  const fail = (e: unknown) => setMsg({ ok: false, text: errText(e, '실패했어요') })
  const done = (text: string) => { setMsg({ ok: true, text }); setQty({}); setInvoice(''); setMemo(''); setClosing(false); setDateEdit(null); load(); onChanged(text) }
  const receiving = d.status === 'CONFIRMED' || d.status === 'PARTIAL_RECEIVED'
  const openItems = d.items.filter((i) => i.status === 'WAITING' || i.status === 'PARTIAL_RECEIVED')
  const total = d.items.reduce((s, i) => s + i.orderQty * i.unitPrice, 0)
  const fillAll = () => setQty(Object.fromEntries(openItems.map((i) => [i.seq, { normal: String(i.orderQty - i.receivedQty), defect: '0' }])))
  const receive = () => {
    const lines = openItems.map((i) => ({ seq: i.seq, normal: Number(qty[i.seq]?.normal || 0), defect: Number(qty[i.seq]?.defect || 0) }))
      .filter((l) => l.normal > 0 || l.defect > 0)
    if (lines.length === 0) { setMsg({ ok: false, text: '들어온 수량을 적어 주세요' }); return }
    receivePurchaseOrder(no, invoice.trim(), memo.trim(), lines).then((r) => done(`입고 ${r.no}를 확정했어요. 재고에 바로 반영됐어요`), fail)
  }

  return (
    <div className="work-panel">
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      <p className="admin-muted">
        거래처 <b>{d.partnerName}</b>{d.partnerStatus === 'SUSPENDED' && <span className="fault-seller"> (거래 중지)</span>}
        {d.partnerPhone && <> · {d.partnerPhone}</>}{d.partnerEmail && <> · {d.partnerEmail}</>}
        {' '}· 입고 위치 {d.locationName} · 작성 {d.createdBy ?? '-'} {shortDt(d.createdAt)}
        {d.confirmedAt && <> · 확정 {shortDt(d.confirmedAt)}</>}
        {d.memo && <><br />비고: {d.memo}</>}
        {d.closeReason && <><br /><b>마감 사유:</b> {d.closeReason}</>}
      </p>
      {canOrder && (
        <div className="row-actions" style={{ margin: '8px 0' }}>
          {d.status === 'DRAFT' && <Link className="btn-sub small" to={`/admin/purchase-orders/new?edit=${encodeURIComponent(no)}`}>발주서 고치기</Link>}
          {d.status === 'DRAFT' && <button type="button" className="btn-dark small"
            onClick={() => { if (confirm('거래처가 수량·단가·날짜를 확인했나요? 확정하면 품목을 고칠 수 없어요.')) confirmPurchaseOrder(no).then(() => done('발주를 확정했어요'), fail) }}>발주 확정</button>}
          {(d.status === 'DRAFT' || (d.status === 'CONFIRMED' && d.receipts.length === 0)) && <button type="button" className="btn-link"
            onClick={() => { if (confirm('발주를 취소할까요? 되돌릴 수 없어요.')) cancelPurchaseOrder(no).then(() => done('발주를 취소했어요'), fail) }}>발주 취소</button>}
          {d.status === 'PARTIAL_RECEIVED' && !closing && <button type="button" className="btn-sub small" onClick={() => setClosing(true)}>잔량 마감</button>}
        </div>
      )}
      {closing && (
        <div className="pack-form" style={{ maxWidth: 560 }}>
          <label>마감 사유 (필수, 덜 들어온 수량은 더 받지 않아요)
            <input value={reason} onChange={(e) => setReason(e.target.value)} placeholder="예: 원단 단종으로 잔량 생산 불가" /></label>
          <div className="row-actions">
            <button type="button" className="btn-dark small" disabled={!reason.trim()} onClick={() => closePurchaseOrder(no, reason.trim()).then(() => done('발주를 마감했어요'), fail)}>마감</button>
            <button type="button" className="btn-link" onClick={() => setClosing(false)}>닫기</button>
          </div>
        </div>
      )}

      <table className="admin-table order-table" style={{ marginTop: 8 }}>
        <thead><tr>
          <th>#</th><th>상품 / SKU</th><th>옵션</th><th className="num">발주</th><th className="num">입고 누계</th><th className="num">남은 수량</th>
          <th className="num">단가</th><th className="num">금액</th><th>입고 예정일</th><th>상태</th>
          {canReceive && receiving && <th>이번 입고 (정상 / 불량)</th>}
        </tr></thead>
        <tbody>
          {d.items.map((i) => {
            const remain = i.orderQty - i.receivedQty
            const open = i.status === 'WAITING' || i.status === 'PARTIAL_RECEIVED'
            return (
              <tr key={i.seq}>
                <td>{i.seq}</td>
                <td>{i.productName}<br /><small className="admin-muted mono">{i.skuCode}</small></td>
                <td>{i.colorName} / {i.sizeName}</td>
                <td className="num">{i.orderQty}</td>
                <td className="num">{i.receivedQty}</td>
                <td className="num">{open ? <b>{remain}</b> : '-'}</td>
                <td className="num">{won(i.unitPrice)}</td>
                <td className="num">{won(i.unitPrice * i.orderQty)}</td>
                <td className="mono">
                  {i.expectedDate}
                  {i.dateChangeReason && <><br /><small className="admin-muted">변경: {i.dateChangeReason}</small></>}
                  {open && receiving && (canOrder || canReceive) && dateEdit?.seq !== i.seq &&
                    <><br /><button type="button" className="btn-link small" onClick={() => setDateEdit({ seq: i.seq, date: i.expectedDate, reason: '' })}>날짜 바꾸기</button></>}
                  {dateEdit?.seq === i.seq && (
                    <span className="pack-form" style={{ marginTop: 4 }}>
                      <input type="date" value={dateEdit.date} onChange={(e) => setDateEdit({ ...dateEdit, date: e.target.value })} />
                      <input value={dateEdit.reason} onChange={(e) => setDateEdit({ ...dateEdit, reason: e.target.value })} placeholder="바꾸는 사유 (필수)" />
                      <span className="row-actions">
                        <button type="button" className="btn-dark small" disabled={!dateEdit.reason.trim()}
                          onClick={() => changeExpectedDate(no, i.seq, dateEdit.date, dateEdit.reason.trim()).then(() => done('입고 예정일을 바꿨어요'), fail)}>저장</button>
                        <button type="button" className="btn-link small" onClick={() => setDateEdit(null)}>닫기</button>
                      </span>
                    </span>
                  )}
                </td>
                <td><span className="ship-status">{PO_ITEM_STATUS[i.status]}</span></td>
                {canReceive && receiving && <td>{open ? (
                  <span className="inline-fields">
                    <input type="number" min={0} max={remain} value={qty[i.seq]?.normal ?? ''} placeholder="정상" style={{ width: 64 }} aria-label={`${i.seq}번 정상 수량`}
                           onChange={(e) => setQty({ ...qty, [i.seq]: { normal: e.target.value, defect: qty[i.seq]?.defect ?? '' } })} />
                    <input type="number" min={0} max={remain} value={qty[i.seq]?.defect ?? ''} placeholder="불량" style={{ width: 64 }} aria-label={`${i.seq}번 불량 수량`}
                           onChange={(e) => setQty({ ...qty, [i.seq]: { normal: qty[i.seq]?.normal ?? '', defect: e.target.value } })} />
                  </span>) : '-'}</td>}
              </tr>
            )
          })}
          <tr><td colSpan={7} className="num"><b>합계</b></td><td className="num"><b>{won(total)}</b></td><td colSpan={canReceive && receiving ? 3 : 2} /></tr>
        </tbody>
      </table>

      {canReceive && receiving && (
        <div className="pack-form" style={{ marginTop: 10, maxWidth: 720 }}>
          <strong>입고 처리 (검수 끝난 수량)</strong>
          <span className="admin-muted">정상은 판매 재고로, 불량은 "불량" 등급으로 들어가요. 불량 처분(폐기·협력사 반품)은 재고 조정에서 해요. 남은 수량보다 많이는 못 받아요.</span>
          <div className="row-actions">
            <button type="button" className="btn-sub small" onClick={fillAll}>남은 수량 전부 정상으로 채우기</button>
          </div>
          <div className="inline-fields">
            <input value={invoice} onChange={(e) => setInvoice(e.target.value)} placeholder="거래명세서 번호 (대금 대조용)" maxLength={50} style={{ minWidth: 220 }} />
            <input value={memo} onChange={(e) => setMemo(e.target.value)} placeholder="입고 비고 (예: 상자 1개 외관 파손)" maxLength={1000} style={{ minWidth: 300 }} />
            <button type="button" className="btn-dark" onClick={receive}>입고 확정</button>
          </div>
        </div>
      )}

      <h3 style={{ margin: '14px 0 6px', fontSize: '0.92rem' }}>입고 이력 {d.receipts.length}건</h3>
      {d.receipts.length === 0 ? <p className="admin-muted">아직 들어온 입고가 없어요.</p> : (
        <table className="admin-table order-table">
          <thead><tr><th>입고번호</th><th>입고 확정</th><th>거래명세서</th><th className="num">정상</th><th className="num">불량</th><th>품목</th><th>검수</th><th>비고</th></tr></thead>
          <tbody>{d.receipts.map((r) => (
            <tr key={r.no}>
              <td className="mono">{r.no}</td><td className="mono">{shortDt(r.confirmedAt)}</td><td className="mono">{r.invoiceNo ?? '-'}</td>
              <td className="num">{r.normal}</td><td className="num">{r.defect > 0 ? <b className="fault-seller">{r.defect}</b> : 0}</td>
              <td><small>{r.lines.join(', ')}</small></td><td>{r.by ?? '-'}</td><td><small>{r.memo ?? '-'}</small></td>
            </tr>
          ))}</tbody>
        </table>
      )}
    </div>
  )
}
