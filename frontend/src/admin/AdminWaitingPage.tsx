import { Fragment, useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import type { Page } from '../api/admin'
import { cancelShipments, fetchWaiting, pickUp, type BulkResult, type WaitingRow } from '../api/adminOrder'
import ShipmentWorkPanel from './ShipmentWorkPanel'
import { BulkResultBox, DueBadge, ListTools, Pager, ReasonDialog, SearchPanel } from './orderUi'
import { ORDER_KEYWORDS, shortDt, useOrderQuery, won, type KeywordOption } from './orderQuery'
import { useAdmin } from './useAdmin'
import { PaymentCancelDialog } from './PaymentCancelDialog'
import { CANCEL_ROLES, SHIP_TYPE_LABEL } from '../api/adminOrder'

const SHIP_ROLES = ['SUPER', 'WAREHOUSE']
const STATUS: Record<WaitingRow['shipmentStatus'], string> = { INSTRUCTED: '출고 지시', PICKING: '피킹 중', PACKED: '포장 완료' }
const ROUND: Record<string, string> = { AM: '오전', PM: '오후' }
const SORTS = [
  { value: 'SHIP_DUE', label: '출고 기한 빠른 순' },
  { value: 'INSTRUCTED_ASC', label: '지시일 오래된 순' },
  { value: 'INSTRUCTED_DESC', label: '지시일 최근 순' },
]
const KEYWORDS: KeywordOption[] = [
  ...ORDER_KEYWORDS,
  { value: 'SHIPMENT_NO', label: '출고번호', placeholder: 'S20261205-12345678 (앞부분만 넣어도 돼요)' },
  { value: 'TRACKING_NO', label: '송장번호', placeholder: '숫자 (앞부분만 넣어도 돼요)' },
]

// 배송 대기 관리 (카페24 같은 이름 화면 참고): 출고 지시 ~ 포장 완료.
// 줄의 [작업]으로 피킹·포장·송장을 하고, 체크한 출고를 [배송중 처리](택배 집하 → 재고 차감)로 넘겨요
export default function AdminWaitingPage() {
  const { me } = useAdmin()
  const canShip = SHIP_ROLES.includes(me?.roleCode ?? '')
  const [query, setQuery] = useOrderQuery()
  const [data, setData] = useState<Page<WaitingRow> | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [checked, setChecked] = useState<Set<string>>(new Set())
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<{ title: string; r: BulkResult } | null>(null)
  const [canceling, setCanceling] = useState(false)
  const [payCancel, setPayCancel] = useState<WaitingRow | null>(null)
  const canCancel = CANCEL_ROLES.includes(me?.roleCode ?? '')
  const [openNo, setOpenNo] = useState<string | null>(null)   // 작업 펼친 출고

  const [reloadKey, setReloadKey] = useState(0)   // 처리 뒤 목록 다시 불러오기
  const queryKey = JSON.stringify(query)

  useEffect(() => {
    let alive = true
    fetchWaiting(JSON.parse(queryKey)).then(
      (d) => { if (alive) { setData(d); setChecked(new Set()); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.problems : ['목록을 불러오지 못했어요']) } },
    )
    return () => { alive = false }
  }, [queryKey, reloadKey])

  const rows = data?.items ?? []
  const allChecked = rows.length > 0 && rows.every((r) => checked.has(r.shipmentNo))
  const toggleAll = () => setChecked(allChecked ? new Set() : new Set(rows.map((r) => r.shipmentNo)))
  const toggle = (no: string) => setChecked((s) => { const n = new Set(s); if (n.has(no)) n.delete(no); else n.add(no); return n })
  const selected = [...checked]

  const cancel = async (reason: string) => {
    setCanceling(false)
    setBusy(true)
    try {
      setResult({ title: '출고 취소', r: await cancelShipments(selected, reason) })
      setChecked(new Set())
      setReloadKey((k) => k + 1)
    } catch (e) {
      setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요'])
    } finally {
      setBusy(false)
    }
  }

  const ship = async () => {
    setBusy(true)
    try {
      setResult({ title: '배송중 처리(택배 집하)', r: await pickUp(selected) })
      setChecked(new Set())
      setReloadKey((k) => k + 1)
    } catch (e) {
      setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요'])
    } finally {
      setBusy(false)
    }
  }

  const actions = (
    <div className="order-actions">
      <button type="button" className="btn-dark" disabled={!canShip || busy || selected.length === 0}
        title={canShip ? '포장 완료 + 송장이 있는 출고를 택배 집하로 기록해요(재고가 빠져요)' : '최고 관리자·물류센터만 할 수 있어요'}
        onClick={() => { if (window.confirm(`${selected.length}건을 배송중 처리할까요? 택배 집하로 기록되고 재고가 빠져요.`)) void ship() }}>배송중 처리</button>
      <button type="button" className="btn-sub" disabled={!canShip || busy || selected.length === 0}
        title={canShip ? '' : '최고 관리자·물류센터만 할 수 있어요'} onClick={() => setCanceling(true)}>출고 취소</button>
      <button type="button" className="btn-sub" disabled={!canCancel || busy || selected.length !== 1}
        title={canCancel ? '출고 1건을 골라 그 주문의 결제를 전액 취소해요(출고도 함께 취소)' : '최고 관리자·고객센터만 할 수 있어요'}
        onClick={() => setPayCancel(rows.find((r) => r.shipmentNo === selected[0]) ?? null)}>결제 취소</button>
      <span className="admin-muted">{selected.length > 0 ? `${selected.length}건 선택` : '출고를 골라 주세요'}</span>
    </div>
  )

  return (
    <section>
      <h1 className="admin-title">배송 대기 관리</h1>
      <SearchPanel query={query} onSearch={setQuery} dateLabel="출고 지시일" keywordOptions={KEYWORDS} />

      <BulkResultBox result={result} onClose={() => setResult(null)} />
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      {payCancel && (
        <PaymentCancelDialog orderNo={payCancel.orderNo} amount={payCancel.finalAmount}
          onClose={() => setPayCancel(null)} onDone={() => setReloadKey((k) => k + 1)} />
      )}
      {canceling && (
        <ReasonDialog title={`출고 취소 (${selected.length}건)`} busy={busy}
          help="포장 완료까지만 취소할 수 있어요. 주문 상품은 결제 완료(배송 준비중)로 돌아가고, 재고 예약은 그대로예요."
          onCancel={() => setCanceling(false)} onSubmit={cancel} />
      )}

      <div className="order-list-head">
        {actions}
        <ListTools query={query} onChange={setQuery} sorts={SORTS} />
      </div>
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead>
            <tr>
              <th className="chk"><input type="checkbox" checked={allChecked} onChange={toggleAll} aria-label="모두 선택" /></th>
              <th>출고 지시일</th>
              <th>출고번호</th>
              <th>출고 상태</th>
              <th>주문번호</th>
              <th>주문자</th>
              <th>상품명</th>
              <th className="num">수량</th>
              <th className="num">총 실결제금액</th>
              <th>운송장 정보</th>
              <th>출고 기한</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            {data && rows.length === 0 && <tr><td colSpan={12} className="admin-empty">배송 대기 중인 출고가 없어요.</td></tr>}
            {rows.map((r) => (
              <Fragment key={r.shipmentNo}>
              <tr className={checked.has(r.shipmentNo) ? 'open' : ''}>
                <td className="chk"><input type="checkbox" checked={checked.has(r.shipmentNo)} onChange={() => toggle(r.shipmentNo)} aria-label={`${r.shipmentNo} 선택`} /></td>
                <td>{shortDt(r.instructedAt)}{r.round && <><br /><small className="admin-muted">{ROUND[r.round]} 회차</small></>}</td>
                <td className="mono">{r.shipmentNo}{SHIP_TYPE_LABEL[r.shipmentType] && <span className="type-badge">{SHIP_TYPE_LABEL[r.shipmentType]}</span>}<br /><small className="admin-muted">{r.locationName}</small></td>
                <td>
                  <span className={`ship-status ship-${r.shipmentStatus.toLowerCase()}`}>{STATUS[r.shipmentStatus]}</span>
                  {r.shipmentStatus !== 'PACKED' && <><br /><small className="admin-muted">피킹 {r.pickedCount}/{r.quantity}</small></>}
                </td>
                <td className="mono">{r.orderNo}</td>
                <td>{r.ordererName}<br /><small className="admin-muted">→ {r.recipientName}</small></td>
                <td>{r.orderName}</td>
                <td className="num">{r.quantity}</td>
                <td className="num">{won(r.finalAmount)}</td>
                <td className="mono">
                  {r.trackingNo ?? <span className="admin-muted">-</span>}
                  {r.addressChanged && <><br /><small className="due-late">배송지 변경됨</small></>}
                </td>
                <td><DueBadge due={r.shipDueDate} /></td>
                <td><button type="button" className="btn-sub" onClick={() => setOpenNo(openNo === r.shipmentNo ? null : r.shipmentNo)}>
                  {openNo === r.shipmentNo ? '닫기' : '작업'}</button></td>
              </tr>
              {openNo === r.shipmentNo && (
                <tr className="work-row"><td colSpan={12}>
                  <ShipmentWorkPanel shipmentNo={r.shipmentNo} canShip={canShip} onChanged={() => setReloadKey((k) => k + 1)} />
                </td></tr>
              )}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
      <div className="order-list-head bottom">{actions}</div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => setQuery({ page: p })} />}
    </section>
  )
}
