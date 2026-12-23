import { Fragment, useCallback, useEffect, useState } from 'react'
import { can } from '../api/admin'
import { Link, useNavigate, useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import {
  ADJUST_LABEL, ADJUST_STATUS, ADJUST_TYPES, GRADE_LABEL, INVENTORY_EDIT_ROLES, adjustStock, approveAdjustment, cancelAdjustment,
  fetchAdjustments, fetchLocations, fetchSku, fetchStock, receiveStock, setSafetyStock,
  type AdjustmentRow, type Location, type SkuDetail, type StockPage, type StockRow,
} from '../api/adminInventory'
import { PURCHASE_ORDER_ROLES } from '../api/purchase'
import { Pager } from './orderUi'
import { previewSoldOut, runSoldOut, type SoldOutCandidate } from '../api/adminOrder'
import { shortDt } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const VIEWS = [
  { value: 'ALL', label: '전체 재고' },
  { value: 'SOLD_OUT', label: '품절' },
  { value: 'LOW', label: '품절 임박' },
  { value: 'OTHER_GRADE', label: '불량·보류·검수 대기' },
  { value: 'ADJUST', label: '재고 조정 내역' },
]

// 재고 관리 (카페24 "재고 관리·품절 재고 관리·안전 재고 관리" 참고). 줄을 누르면 위치·등급별 잔고와 원장, 입고·조정
export default function AdminInventoryPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = can(me, INVENTORY_EDIT_ROLES)
  const canSoldOut = can(me, 'payment.cancel')   // 판매 후 품절 취소는 돈을 돌려주는 일
  const [params, setParams] = useSearchParams()
  const view = params.get('view') ?? 'ALL'
  const [keyword, setKeyword] = useState(params.get('keyword') ?? '')
  const [data, setData] = useState<StockPage | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [open, setOpen] = useState<number | null>(null)
  const [locations, setLocations] = useState<Location[]>([])
  const [reload, setReload] = useState(0)
  const [picked, setPicked] = useState<number[]>([])
  const canOrder = can(me, PURCHASE_ORDER_ROLES)
  const nav = useNavigate()
  // 품절·품절 임박 화면에서만 골라서 바로 발주서로
  const pickable = canOrder && (view === 'SOLD_OUT' || view === 'LOW')
  const key = params.toString()

  useEffect(() => { fetchLocations().then(setLocations, () => {}) }, [])
  useEffect(() => {
    if (view === 'ADJUST') return
    let alive = true
    const p = new URLSearchParams(key)
    fetchStock({ view: p.get('view') ?? undefined, keyword: p.get('keyword') ?? undefined, sort: p.get('sort') ?? undefined,
      page: Number(p.get('page') ?? '1') || 1, size: 50 }).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) setError(e instanceof ApiError ? e.message : '불러오지 못했어요') },
    )
    return () => { alive = false }
  }, [key, view, reload])

  const set = (next: Record<string, string | number>) => {
    const p = new URLSearchParams(params)
    for (const [k, v] of Object.entries(next)) if (v === '' || (k === 'view' && v === 'ALL') || (k === 'page' && v === 1)) p.delete(k); else p.set(k, String(v))
    setParams(p)
    setOpen(null)
    setPicked([])
  }
  const pick = (id: number) => setPicked((x) => (x.includes(id) ? x.filter((v) => v !== id) : [...x, id]))
  const pageIds = data?.items.filter((r) => r.skuStatus === 'ON_SALE').map((r) => r.skuId) ?? []
  const allPicked = pageIds.length > 0 && pageIds.every((id) => picked.includes(id))
  const cols = pickable ? 13 : 12

  return (
    <section>
      <h1 className="admin-title">재고 관리</h1>
      <div className="order-tabs" role="tablist">
        {VIEWS.map((v) => (
          <button key={v.value} type="button" className={view === v.value ? 'on' : ''} onClick={() => set({ view: v.value, page: 1 })}>
            {v.label}{v.value === 'SOLD_OUT' && data && <b>{data.soldOutCount}</b>}{v.value === 'LOW' && data && <b>{data.lowCount}</b>}
          </button>
        ))}
      </div>
      {view === 'ADJUST' ? <AdjustmentList canEdit={canEdit} /> : <>
        <div className="inventory-bar">
          <form className="scan-form" onSubmit={(e) => { e.preventDefault(); set({ keyword: keyword.trim(), page: 1 }) }}>
            <input value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder="상품명·상품 코드·SKU 코드" />
            <button type="submit" className="btn-dark">검색</button>
          </form>
          <select value={params.get('sort') ?? ''} onChange={(e) => set({ sort: e.target.value, page: 1 })} aria-label="정렬">
            <option value="">상품 코드순</option>
            <option value="AVAILABLE_ASC">판매 가능 적은 순</option>
            <option value="SOLD_DESC">30일 판매 많은 순</option>
          </select>
          {data && <SafetyStock value={data.safetyStock} canEdit={can(me, 'inventory.setting')} onSaved={() => setReload((r) => r + 1)} />}
          {canEdit && <ReceiveForm locations={locations} onDone={() => setReload((r) => r + 1)} />}
          {pickable && <button type="button" className="btn-dark" disabled={picked.length === 0}
            onClick={() => nav(`/admin/purchase-orders/new?skus=${picked.join(',')}`)}>발주서 만들기{picked.length > 0 && ` (${picked.length})`}</button>}
        </div>
        {pickable && <p className="admin-muted">발주할 SKU를 골라 [발주서 만들기]를 누르면 추천 수량·단가가 채워진 발주서로 가요. 입고 예정이 있으면 그만큼 덜 추천해요.</p>}
        {error && <p className="form-error">{error}</p>}
        <div className="admin-table-wrap">
          <table className="admin-table order-table">
            <thead>
              <tr>
                {pickable && <th><input type="checkbox" checked={allPicked} aria-label="이 쪽 전부 고르기"
                  onChange={() => setPicked(allPicked ? picked.filter((id) => !pageIds.includes(id)) : [...new Set([...picked, ...pageIds])])} /></th>}
                <th>상품</th><th>SKU 코드</th><th>옵션</th><th>판매 상태</th>
                <th className="num">실재고</th><th className="num">예약</th><th className="num">판매 가능</th>
                <th className="num">검수 대기</th><th className="num">불량</th><th className="num">보류</th><th className="num">입고 예정</th><th className="num">30일 판매</th>
              </tr>
            </thead>
            <tbody>
              {data && data.items.length === 0 && <tr><td colSpan={cols} className="admin-empty">해당하는 재고가 없어요.</td></tr>}
              {data?.items.map((r) => (
                <Fragment key={r.skuId}>
                  <tr className={open === r.skuId ? 'row-open' : ''} style={{ cursor: 'pointer' }} onClick={() => setOpen(open === r.skuId ? null : r.skuId)}>
                    {pickable && <td onClick={(e) => e.stopPropagation()}>{r.skuStatus === 'ON_SALE' &&
                      <input type="checkbox" checked={picked.includes(r.skuId)} onChange={() => pick(r.skuId)} aria-label={`${r.skuCode} 고르기`} />}</td>}
                    <td><Link to={`/admin/products/${encodeURIComponent(r.productCode)}`} onClick={(e) => e.stopPropagation()}>{r.productName}</Link><br /><small className="admin-muted mono">{r.productCode}</small></td>
                    <td className="mono">{r.skuCode}</td>
                    <td>{r.colorName} / {r.sizeName}</td>
                    <td>{r.productStatus !== 'ON_SALE' ? <small className="admin-muted">상품 {r.productStatus === 'DRAFT' ? '작성 중' : '판매 안 함'}</small>
                      : r.skuStatus !== 'ON_SALE' ? <small className="admin-muted">옵션 중지</small> : '판매 중'}</td>
                    <td className="num">{r.onHand}</td>
                    <td className="num">{r.reserved}</td>
                    <td className="num">{availableCell(r, data.safetyStock)}</td>
                    <td className="num">{r.inspection || '-'}</td>
                    <td className="num">{r.defect || '-'}</td>
                    <td className="num">{r.hold || '-'}</td>
                    <td className="num">{r.incoming > 0 ? <b className="num-blue" title="확정·부분 입고 발주에서 아직 안 들어온 수량">{r.incoming}</b> : '-'}</td>
                    <td className="num">{r.sold30d}</td>
                  </tr>
                  {open === r.skuId && <tr className="work-row"><td colSpan={cols}><SkuPanel skuId={r.skuId} skuCode={r.skuCode} canEdit={canEdit} canSoldOut={canSoldOut} locations={locations} onChanged={() => setReload((x) => x + 1)} /></td></tr>}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
        {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => set({ page: p })} />}
      </>}
    </section>
  )
}

function availableCell(r: StockRow, safety: number) {
  if (r.available <= safety) return <b className="fault-seller">{r.available} 품절</b>
  if (r.available <= safety + 3) return <b className="due-soon-text">{r.available}</b>
  return <b>{r.available}</b>
}

function SafetyStock({ value, canEdit, onSaved }: { value: number; canEdit: boolean; onSaved: () => void }) {
  const [v, setV] = useState(String(value))
  const [err, setErr] = useState<string | null>(null)
  return (
    <span className="safety-stock" title="판매 가능 재고가 이 수 이하면 쇼핑몰에 품절로 보여요 (오버셀 방지)">
      안전 재고 {canEdit
        ? <><input type="number" min={0} max={100} value={v} onChange={(e) => setV(e.target.value)} style={{ width: 56 }} />
          <button type="button" className="btn-sub small" onClick={() => setSafetyStock(Number(v)).then(onSaved, (e) => setErr(e instanceof ApiError ? e.message : '실패'))}>저장</button></>
        : <b>{value}</b>}개{err && <small className="fault-seller"> {err}</small>}
    </span>
  )
}

function ReceiveForm({ locations, onDone }: { locations: Location[]; onDone: () => void }) {
  const [open, setOpen] = useState(false)
  const [loc, setLoc] = useState('')
  const [sku, setSku] = useState('')
  const [qty, setQty] = useState('1')
  const [memo, setMemo] = useState('')
  const [msg, setMsg] = useState<string | null>(null)
  if (!open) return <button type="button" className="btn-sub" onClick={() => setOpen(true)}>기타 입고</button>
  return (
    <div className="reason-dialog">
      <strong>기타 입고 (발주 없이 들어온 재고)</strong>
      <p className="admin-muted">SKU 번호는 재고 줄을 누르면 보여요. 입고하면 바로 정상 재고로 들어가요.</p>
      <label>위치 <select value={loc} onChange={(e) => setLoc(e.target.value)}>
        <option value="">고르세요</option>{locations.map((l) => <option key={l.id} value={l.id}>{l.name}</option>)}
      </select></label>
      <label>SKU 번호 <input value={sku} onChange={(e) => setSku(e.target.value)} /></label>
      <label>수량 <input type="number" min={1} value={qty} onChange={(e) => setQty(e.target.value)} /></label>
      <textarea value={memo} onChange={(e) => setMemo(e.target.value)} placeholder="사유 (필수, 예: 촬영 샘플 반환)" />
      {msg && <p className="form-error">{msg}</p>}
      <div className="reason-dialog-actions">
        <button type="button" className="btn-dark" disabled={!loc || !sku || !memo.trim()} onClick={() => {
          receiveStock(Number(loc), [{ skuId: Number(sku), normal: Number(qty), defect: 0 }], memo.trim())
            .then(() => { setOpen(false); setMemo(''); onDone() }, (e) => setMsg(e instanceof ApiError ? e.message : '입고하지 못했어요'))
        }}>입고</button>
        <button type="button" className="btn-sub" onClick={() => setOpen(false)}>닫기</button>
      </div>
    </div>
  )
}

function SkuPanel({ skuId, skuCode, canEdit, canSoldOut, locations, onChanged }: {
  skuId: number; skuCode: string; canEdit: boolean; canSoldOut: boolean; locations: Location[]; onChanged: () => void
}) {
  const [d, setD] = useState<SkuDetail | null>(null)
  const [type, setType] = useState('STOCKTAKE_DIFF')
  const [from, setFrom] = useState('')
  const [to, setTo] = useState('')
  const [fromGrade, setFromGrade] = useState('NORMAL')
  const [toGrade, setToGrade] = useState('NORMAL')
  const [qty, setQty] = useState('')
  const [reason, setReason] = useState('')
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const load = useCallback(() => { fetchSku(skuId).then(setD, () => {}) }, [skuId])
  useEffect(load, [load])
  if (!d) return <p className="admin-muted">불러오는 중…</p>
  const submit = () => adjustStock({
    type, skuId, fromLocationId: Number(from), toLocationId: type === 'MOVE' ? Number(to) : null, fromGrade,
    toGrade: type === 'GRADE_CHANGE' ? toGrade : null, quantity: Number(qty), reason: reason.trim(),
  }).then((r) => {
    setMsg({ ok: true, text: ['MOVE', 'GRADE_CHANGE'].includes(type) ? `반영했어요 (${r.no})` : `조정 ${r.no}을 만들었어요. 다른 관리자가 승인하면 반영돼요` })
    setQty(''); setReason(''); load(); onChanged()
  }, (e) => setMsg({ ok: false, text: e instanceof ApiError ? e.message : '조정하지 못했어요' }))

  return (
    <div className="work-panel">
      <div className="work-grid">
        <div className="work-step">
          <h3>위치·등급별 잔고 <small>SKU 번호 {d.skuId}</small></h3>
          <table className="pick-table"><tbody>
            {d.balances.length === 0 && <tr><td className="admin-muted">재고가 없어요.</td></tr>}
            {d.balances.map((b, i) => (
              <tr key={i}><td>{b.locationName}{b.sellable && <small className="admin-muted"> (판매)</small>}</td><td>{GRADE_LABEL[b.grade]}</td>
                <td className="num">{b.onHand}개</td><td className="num">{b.reserved > 0 && `예약 ${b.reserved}`}</td></tr>
            ))}
          </tbody></table>
        </div>
        <div className="work-step">
          <h3>재고 원장 <small>최근 100건</small></h3>
          <div className="ledger-scroll">
            <table className="pick-table"><tbody>
              {d.ledger.map((l, i) => (
                <tr key={i}><td className="mono">{shortDt(l.at)}</td><td>{l.movement}</td><td className="num">{l.change > 0 ? `+${l.change}` : l.change}</td>
                  <td className="num">→ {l.balanceAfter}</td><td><small className="admin-muted">{l.locationName} · {GRADE_LABEL[l.grade]} · {l.voucher} · {l.by}</small></td></tr>
              ))}
            </tbody></table>
          </div>
        </div>
        {canEdit && (
          <div className="work-step">
            <h3>재고 조정</h3>
            {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
            <div className="pack-form">
              <select value={type} onChange={(e) => setType(e.target.value)}>{ADJUST_TYPES.map((t) => <option key={t.value} value={t.value}>{t.label}</option>)}</select>
              <select value={from} onChange={(e) => setFrom(e.target.value)}>
                <option value="">위치</option>{locations.map((l) => <option key={l.id} value={l.id}>{l.name}</option>)}
              </select>
              <select value={fromGrade} onChange={(e) => setFromGrade(e.target.value)}>
                {['NORMAL', 'INSPECTION', 'DEFECT'].map((g) => <option key={g} value={g}>{GRADE_LABEL[g]} 재고에서</option>)}
              </select>
              {type === 'MOVE' && <select value={to} onChange={(e) => setTo(e.target.value)}>
                <option value="">옮길 위치</option>{locations.filter((l) => String(l.id) !== from).map((l) => <option key={l.id} value={l.id}>{l.name}</option>)}
              </select>}
              {type === 'GRADE_CHANGE' && <select value={toGrade} onChange={(e) => setToGrade(e.target.value)}>
                {['NORMAL', 'INSPECTION', 'DEFECT'].filter((g) => g !== fromGrade).map((g) => <option key={g} value={g}>{GRADE_LABEL[g]}(으)로</option>)}
              </select>}
              <input type="number" value={qty} onChange={(e) => setQty(e.target.value)} placeholder={type === 'STOCKTAKE_DIFF' ? '차이 (모자라면 −2)' : '수량'} />
              <input value={reason} onChange={(e) => setReason(e.target.value)} placeholder="사유 (필수)" />
              <button type="button" className="btn-dark" disabled={!from || !qty || !reason.trim()} onClick={() => void submit()}>조정</button>
            </div>
          </div>
        )}
        {canSoldOut && <SoldOutStep skuCode={skuCode} onChanged={() => { load(); onChanged() }} />}
      </div>
    </div>
  )
}

/**
 * 판매 후 품절 취소 (IV-185, O-182): 결제 뒤 재고가 모자란 게 드러나면 결제가 늦은 주문부터 취소·환불하고 고객에게 품절 알림.
 * 재고 수량(파손·분실)은 위 "재고 조정"으로 따로 맞춰요(2인 승인)
 */
function SoldOutStep({ skuCode, onChanged }: { skuCode: string; onChanged: () => void }) {
  const [list, setList] = useState<SoldOutCandidate[] | null>(null)
  const [count, setCount] = useState('1')
  const [why, setWhy] = useState('')
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const load = () => previewSoldOut(skuCode).then(setList, () => setList([]))
  return (
    <div className="work-step">
      <h3>판매 후 품절 취소</h3>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      {list === null
        ? <button type="button" className="btn-sub small" onClick={() => void load()}>예약한 주문 보기</button>
        : <>
          <p className="admin-muted">출고 전 예약 {list.length}건 (결제 늦은 순 — 이 순서로 취소해요)</p>
          <table className="pick-table"><tbody>
            {list.slice(0, 5).map((c) => <tr key={`${c.orderNo}-${c.orderItemSeq}`}><td className="mono">{c.orderNo}-{c.orderItemSeq}</td><td>{c.paidAt ? shortDt(c.paidAt) : '-'}</td></tr>)}
          </tbody></table>
          <div className="pack-form">
            <input type="number" min={1} max={50} value={count} onChange={(e) => setCount(e.target.value)} aria-label="모자란 수량" />
            <input value={why} onChange={(e) => setWhy(e.target.value)} placeholder="품절 사유 (필수, 예: 검수 중 파손 2개)" />
            <button type="button" className="btn-dark" disabled={busy || !why.trim() || list.length === 0}
              onClick={() => {
                if (!window.confirm(`결제가 늦은 주문부터 ${count}개를 취소하고 환불할까요? 고객에게 품절 안내가 가요.`)) return
                setBusy(true)
                runSoldOut(skuCode, Number(count), why.trim()).then((r) => {
                  setMsg({ ok: r.skipped.length === 0, text: `${r.canceled.length}건 취소했어요` + (r.skipped.length ? ` · 건너뜀: ${r.skipped.join(' / ')}` : '') })
                  setWhy(''); void load(); onChanged()
                }, (e) => setMsg({ ok: false, text: e instanceof ApiError ? e.message : '처리하지 못했어요' })).finally(() => setBusy(false))
              }}>품절 취소</button>
          </div>
        </>}
    </div>
  )
}

function AdjustmentList({ canEdit }: { canEdit: boolean }) {
  const [rows, setRows] = useState<AdjustmentRow[]>([])
  const [pending, setPending] = useState(true)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const load = useCallback(() => { fetchAdjustments(pending ? 'PENDING' : 'ALL').then(setRows, () => setRows([])) }, [pending])
  useEffect(load, [load])
  const act = (p: Promise<void>, ok: string) => p.then(() => { setMsg({ ok: true, text: ok }); load() }, (e) => setMsg({ ok: false, text: e instanceof ApiError ? e.message : '실패' }))
  return (
    <>
      <div className="list-tools"><label><input type="checkbox" checked={pending} onChange={(e) => setPending(e.target.checked)} /> 승인 대기만</label></div>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>조정 번호</th><th>종류</th><th>상품 / SKU</th><th>위치 · 등급</th><th className="num">수량</th><th>사유</th><th>요청</th><th>상태</th><th /></tr></thead>
          <tbody>
            {rows.length === 0 && <tr><td colSpan={9} className="admin-empty">{pending ? '승인 기다리는 조정이 없어요.' : '조정 내역이 없어요.'}</td></tr>}
            {rows.map((r) => (
              <tr key={r.adjustmentNo}>
                <td className="mono">{r.adjustmentNo}</td>
                <td>{ADJUST_LABEL[r.type] ?? r.type}</td>
                <td>{r.productName}<br /><small className="admin-muted mono">{r.skuCode} · {r.option}</small></td>
                <td>{r.fromLocation}{r.toLocation && ` → ${r.toLocation}`}<br /><small className="admin-muted">{GRADE_LABEL[r.fromGrade]}{r.toGrade && r.toGrade !== r.fromGrade && ` → ${GRADE_LABEL[r.toGrade]}`}</small></td>
                <td className="num">{r.quantity}</td>
                <td>{r.reason}</td>
                <td>{r.createdBy}<br /><small className="admin-muted">{shortDt(r.createdAt)}</small></td>
                <td>{ADJUST_STATUS[r.status]}{r.approvedBy && <><br /><small className="admin-muted">승인 {r.approvedBy}</small></>}</td>
                <td>{canEdit && r.status === 'PENDING_APPROVAL' && <>
                  {!r.mine && <button type="button" className="btn-dark" onClick={() => void act(approveAdjustment(r.adjustmentNo), '승인했어요. 재고에 반영됐어요')}>승인</button>}
                  {r.mine && <small className="admin-muted">다른 관리자 승인 필요 </small>}
                  <button type="button" className="btn-link" onClick={() => void act(cancelAdjustment(r.adjustmentNo), '취소했어요')}>취소</button>
                </>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  )
}
