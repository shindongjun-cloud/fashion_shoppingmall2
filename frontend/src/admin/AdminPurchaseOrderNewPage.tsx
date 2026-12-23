import { useEffect, useMemo, useState } from 'react'
import { can } from '../api/admin'
import { Link, useNavigate, useOutletContext, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import { fetchLocations, fetchStock, type Location, type StockRow } from '../api/adminInventory'
import {
  PURCHASE_ORDER_ROLES, createPurchaseOrder, fetchPartners, fetchPurchaseOrder, fetchSuggestions, updatePurchaseOrder, type PartnerRow,
} from '../api/purchase'
import { ymd } from './orderQuery'
import type { AdminCtx } from './useAdmin'

const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.problems.join(' / ') : fallback)
const won = (n: number) => `${n.toLocaleString('ko-KR')}원`

/** 화면에서 고치는 품목 한 줄 (입력값은 글자로 들고 있다가 보낼 때 숫자로) */
type Line = {
  skuId: number; skuCode: string; productName: string; option: string; available: number | null; sold30d: number | null; incoming: number | null
  quantity: string; unitPrice: string; expectedDate: string
}

const nextWeek = () => { const d = new Date(); d.setDate(d.getDate() + 7); return ymd(d) }

// 발주서 만들기 / 고치기(작성 중일 때만). 재고 화면에서 고른 SKU는 ?skus=1,2,3 으로 넘어와 추천 수량·단가가 미리 채워져요
export default function AdminPurchaseOrderNewPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canOrder = can(me, PURCHASE_ORDER_ROLES)
  const [params] = useSearchParams()
  const editNo = params.get('edit')
  const nav = useNavigate()
  const [partners, setPartners] = useState<PartnerRow[]>([])
  const [locations, setLocations] = useState<Location[]>([])
  const [partnerId, setPartnerId] = useState('')
  const [locationId, setLocationId] = useState('')
  const [memo, setMemo] = useState('')
  const [lines, setLines] = useState<Line[]>([])
  const [keyword, setKeyword] = useState('')
  const [found, setFound] = useState<StockRow[] | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)

  useEffect(() => {
    fetchPartners().then(setPartners, () => {})
    fetchLocations().then((l) => {
      const ok = l.filter((x) => x.sellable)
      setLocations(ok)
      setLocationId((v) => v || (ok[0] ? String(ok[0].id) : ''))
    }, () => {})
  }, [])

  // 고치기: 지금 발주서 내용 / 새로: ?skus= 추천값
  useEffect(() => {
    if (editNo) {
      fetchPurchaseOrder(editNo).then((d) => {
        setPartnerId(String(d.partnerId)); setLocationId(String(d.locationId)); setMemo(d.memo ?? '')
        setLines(d.items.map((i) => ({
          skuId: i.skuId, skuCode: i.skuCode, productName: i.productName, option: `${i.colorName} / ${i.sizeName}`, available: null, sold30d: null,
          incoming: null, quantity: String(i.orderQty), unitPrice: String(i.unitPrice), expectedDate: i.expectedDate,
        })))
      }, (e) => setErr(errText(e, '발주서를 불러오지 못했어요')))
      return
    }
    const ids = (params.get('skus') ?? '').split(',').map(Number).filter((n) => n > 0)
    if (ids.length === 0) return
    fetchSuggestions(ids).then((list) => setLines(list.map((s) => ({
      skuId: s.skuId, skuCode: s.skuCode, productName: s.productName, option: `${s.colorName} / ${s.sizeName}`, available: s.available,
      sold30d: s.sold30d, incoming: s.incoming, quantity: String(s.suggestedQty), unitPrice: String(s.suggestedUnitPrice), expectedDate: nextWeek(),
    }))), (e) => setErr(errText(e, '추천 수량을 불러오지 못했어요')))
  }, [editNo, params])

  const total = useMemo(() => lines.reduce((s, l) => s + (Number(l.quantity) || 0) * (Number(l.unitPrice) || 0), 0), [lines])
  const activePartners = partners.filter((p) => p.status === 'ACTIVE' || String(p.id) === partnerId)

  const search = () => {
    if (!keyword.trim()) return
    fetchStock({ keyword: keyword.trim(), page: 1, size: 20 }).then((p) => setFound(p.items), (e) => setErr(errText(e, '찾지 못했어요')))
  }
  const add = (r: StockRow) => {
    if (lines.some((l) => l.skuId === r.skuId)) return
    fetchSuggestions([r.skuId]).then(([s]) => setLines((ls) => [...ls, {
      skuId: r.skuId, skuCode: r.skuCode, productName: r.productName, option: `${r.colorName} / ${r.sizeName}`, available: r.available,
      sold30d: r.sold30d, incoming: r.incoming, quantity: String(s?.suggestedQty ?? 10), unitPrice: String(s?.suggestedUnitPrice ?? 0), expectedDate: nextWeek(),
    }]), (e) => setErr(errText(e, '더하지 못했어요')))
  }
  const change = (i: number, k: 'quantity' | 'unitPrice' | 'expectedDate', v: string) => setLines((ls) => ls.map((l, j) => (j === i ? { ...l, [k]: v } : l)))
  const sameDate = () => { const d = lines[0]?.expectedDate; if (d) setLines((ls) => ls.map((l) => ({ ...l, expectedDate: d }))) }

  const save = () => {
    setErr(null)
    const form = {
      partnerId: partnerId ? Number(partnerId) : null, locationId: locationId ? Number(locationId) : null, memo: memo.trim(),
      items: lines.map((l) => ({ skuId: l.skuId, quantity: Number(l.quantity) || 0, unitPrice: Number(l.unitPrice) || 0, expectedDate: l.expectedDate })),
    }
    setSaving(true)
    const job = editNo ? updatePurchaseOrder(editNo, form).then(() => editNo) : createPurchaseOrder(form).then((r) => r.no)
    job.then((no) => nav(`/admin/purchase-orders?open=${encodeURIComponent(no)}`), (e) => { setErr(errText(e, '저장하지 못했어요')); setSaving(false) })
  }

  if (!canOrder) return <section><h1 className="admin-title">발주서 만들기</h1><p className="form-error">발주서는 대표·상품 담당 관리자만 만들 수 있어요.</p></section>

  return (
    <section>
      <div className="title-row">
        <h1 className="admin-title">{editNo ? `발주서 고치기 ${editNo}` : '발주서 만들기'}</h1>
        <Link to="/admin/purchase-orders" className="btn-sub">발주 목록</Link>
      </div>
      <p className="admin-muted">저장하면 "작성 중"이에요. 거래처가 수량·단가·날짜를 확인하면 발주 관리에서 [발주 확정]해요. 추천 수량 = 안전 재고 + 지난 30일 판매 − 판매 가능 − 입고 예정 (최소 10개), 추천 단가 = 판매가의 40%.</p>
      <div className="form-card">
        <div className="form-grid">
          <label>거래처 (필수)
            <select value={partnerId} onChange={(e) => setPartnerId(e.target.value)}>
              <option value="">거래처를 골라요</option>
              {activePartners.map((p) => <option key={p.id} value={p.id}>{p.name}{p.status !== 'ACTIVE' ? ' (거래 중지)' : ''}</option>)}
            </select>
            {partners.length === 0 && <small className="admin-muted">거래처가 없어요. <Link to="/admin/partners">거래처 관리</Link>에서 먼저 등록해요.</small>}
          </label>
          <label>입고 위치 (필수)
            <select value={locationId} onChange={(e) => setLocationId(e.target.value)}>
              {locations.map((l) => <option key={l.id} value={l.id}>{l.name}</option>)}
            </select>
          </label>
          <label className="wide">비고 (거래처에 전할 말, 포장·라벨 요청 등)
            <input value={memo} onChange={(e) => setMemo(e.target.value)} maxLength={1000} placeholder="예: 폴리백 개별 포장, 케어라벨 한글" />
          </label>
        </div>
      </div>

      <div className="form-card">
        <h2>품목 {lines.length}개 <small className="admin-muted">같은 SKU는 한 번만 넣어요</small></h2>
        <form className="scan-form" onSubmit={(e) => { e.preventDefault(); search() }}>
          <input value={keyword} onChange={(e) => setKeyword(e.target.value)} placeholder="상품명·상품 코드·SKU 코드로 찾아서 더하기" style={{ minWidth: 300 }} />
          <button type="submit" className="btn-dark">찾기</button>
          {found && <button type="button" className="btn-link" onClick={() => setFound(null)}>닫기</button>}
        </form>
        {found && (
          <table className="admin-table order-table">
            <thead><tr><th>상품</th><th>SKU 코드</th><th>옵션</th><th className="num">판매 가능</th><th className="num">입고 예정</th><th className="num">30일 판매</th><th /></tr></thead>
            <tbody>
              {found.length === 0 && <tr><td colSpan={7} className="admin-empty">찾는 SKU가 없어요.</td></tr>}
              {found.map((r) => (
                <tr key={r.skuId}>
                  <td>{r.productName}</td><td className="mono">{r.skuCode}</td><td>{r.colorName} / {r.sizeName}</td>
                  <td className="num">{r.available}</td><td className="num">{r.incoming || '-'}</td><td className="num">{r.sold30d}</td>
                  <td>{lines.some((l) => l.skuId === r.skuId) ? <small className="admin-muted">넣음</small>
                    : <button type="button" className="btn-sub small" onClick={() => add(r)}>더하기</button>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        <table className="admin-table order-table">
          <thead><tr>
            <th>상품 / SKU</th><th>옵션</th><th className="num">판매 가능</th><th className="num">입고 예정</th><th className="num">30일 판매</th>
            <th>발주 수량</th><th>단가 (원)</th><th className="num">금액</th>
            <th>입고 예정일 {lines.length > 1 && <button type="button" className="btn-link small" onClick={sameDate}>첫 줄과 같게</button>}</th><th />
          </tr></thead>
          <tbody>
            {lines.length === 0 && <tr><td colSpan={10} className="admin-empty">품목을 찾아서 더해요. 재고 관리의 품절·품절 임박 화면에서 골라 오면 미리 채워져요.</td></tr>}
            {lines.map((l, i) => (
              <tr key={l.skuId}>
                <td>{l.productName}<br /><small className="admin-muted mono">{l.skuCode}</small></td>
                <td>{l.option}</td>
                <td className="num">{l.available ?? '-'}</td>
                <td className="num">{l.incoming || '-'}</td>
                <td className="num">{l.sold30d ?? '-'}</td>
                <td><input type="number" min={1} max={10000} value={l.quantity} onChange={(e) => change(i, 'quantity', e.target.value)} style={{ width: 80 }} aria-label={`${l.skuCode} 수량`} /></td>
                <td><input type="number" min={0} step={100} value={l.unitPrice} onChange={(e) => change(i, 'unitPrice', e.target.value)} style={{ width: 100 }} aria-label={`${l.skuCode} 단가`} /></td>
                <td className="num">{won((Number(l.quantity) || 0) * (Number(l.unitPrice) || 0))}</td>
                <td><input type="date" value={l.expectedDate} min={ymd(new Date())} onChange={(e) => change(i, 'expectedDate', e.target.value)} aria-label={`${l.skuCode} 입고 예정일`} /></td>
                <td style={{ whiteSpace: 'nowrap' }}><button type="button" className="btn-link" onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))}>빼기</button></td>
              </tr>
            ))}
            {lines.length > 0 && <tr>
              <td colSpan={5} className="num"><b>합계</b></td>
              <td className="num"><b>{lines.reduce((s, l) => s + (Number(l.quantity) || 0), 0)}개</b></td><td />
              <td className="num"><b>{won(total)}</b></td><td colSpan={2} />
            </tr>}
          </tbody>
        </table>
      </div>
      {err && <p className="form-error">{err}</p>}
      <div className="reason-dialog-actions">
        <button type="button" className="btn-dark" disabled={saving} onClick={save}>{editNo ? '저장' : '작성 중으로 저장'}</button>
        <Link to="/admin/purchase-orders" className="btn-sub">취소</Link>
      </div>
    </section>
  )
}
