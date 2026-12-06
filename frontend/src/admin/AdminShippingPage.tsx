import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import type { Page } from '../api/admin'
import { CANCEL_ROLES, SHIP_TYPE_LABEL, deliver, fetchShipping, packingPhotoUrl, resolveNotReceived, type BulkResult, type ShippingRow } from '../api/adminOrder'
import AccidentDialog from './AccidentDialog'
import { BulkResultBox, ListTools, Pager, SearchPanel } from './orderUi'
import { ORDER_KEYWORDS, shortDt, useOrderQuery, type KeywordOption } from './orderQuery'
import { useAdmin } from './useAdmin'

const SHIP_ROLES = ['SUPER', 'WAREHOUSE']
type Tab = 'SHIPPING' | 'DELIVERED' | 'ISSUE' | 'ACCIDENT'
const ISSUE_LABEL: Record<NonNullable<ShippingRow['issue']>, string> = {
  NOT_RECEIVED: '고객 미수령 신고', PICKUP_OVERDUE: '집하 지연', STALLED: '배송 정체',
}
const ISSUE_HELP: Record<NonNullable<ShippingRow['issue']>, string> = {
  NOT_RECEIVED: '자동 구매 확정을 멈췄어요. 택배사·고객 확인 뒤 [신고 처리]',
  PICKUP_OVERDUE: '송장 입력 다음 영업일까지 택배사가 가져가지 않았어요',
  STALLED: '집하 뒤 며칠째 배송 완료가 아니에요. 택배사 조회 확인',
}
const STATUS: Record<ShippingRow['deliveryStatus'], string> = {
  WAITING: '집하 전', PICKED_UP: '집하 완료', IN_TRANSIT: '이동 중', OUT_FOR_DELIVERY: '배송 출발', DELIVERED: '배송 완료', LOST: '분실', BOUNCED: '반송',
}
const PLACES = [
  { value: '', label: '모름(선택 안 함)' },
  { value: 'SELF', label: '본인' },
  { value: 'DOOR', label: '문 앞' },
  { value: 'SECURITY', label: '경비실' },
  { value: 'LOCKER', label: '택배함' },
  { value: 'PROXY', label: '대리 수령' },
]
const PLACE_LABEL: Record<string, string> = Object.fromEntries(PLACES.map((p) => [p.value, p.label]))
const SORTS = [
  { value: 'PICKED_UP_DESC', label: '배송 시작일 최근 순' },
  { value: 'PICKED_UP_ASC', label: '배송 시작일 오래된 순' },
  { value: 'ORDERED_DESC', label: '주문일 최근 순' },
]
const KEYWORDS: KeywordOption[] = [
  ...ORDER_KEYWORDS,
  { value: 'TRACKING_NO', label: '송장번호', placeholder: '숫자 (앞부분만 넣어도 돼요)' },
  { value: 'DELIVERY_NO', label: '배송번호', placeholder: 'D20261205-12345678 (앞부분만 넣어도 돼요)' },
]

// 배송 중 관리 (카페24 같은 이름 화면 참고): 택배 집하 뒤 ~ 배송 완료. 택배사 조회 연동 전이라 [배송완료 처리]는 관리자가 직접 해요
export default function AdminShippingPage() {
  const { me } = useAdmin()
  const canShip = SHIP_ROLES.includes(me?.roleCode ?? '')
  const [params, setParams] = useSearchParams()
  const tabParam = params.get('tab')
  const tab: Tab = tabParam === 'DELIVERED' || tabParam === 'ISSUE' || tabParam === 'ACCIDENT' ? tabParam : 'SHIPPING'
  const canAccident = CANCEL_ROLES.includes(me?.roleCode ?? '')
  const [accident, setAccident] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [resolving, setResolving] = useState<ShippingRow | null>(null)
  const [resolveReason, setResolveReason] = useState('')
  const [query, setQuery] = useOrderQuery()
  const [data, setData] = useState<Page<ShippingRow> | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [checked, setChecked] = useState<Set<string>>(new Set())
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<{ title: string; r: BulkResult } | null>(null)
  const [dialog, setDialog] = useState(false)
  const [place, setPlace] = useState('')
  const [reason, setReason] = useState('')
  const [reloadKey, setReloadKey] = useState(0)
  const queryKey = JSON.stringify(query)

  useEffect(() => {
    let alive = true
    fetchShipping(tab, JSON.parse(queryKey)).then(
      (d) => { if (alive) { setData(d); setChecked(new Set()); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.problems : ['목록을 불러오지 못했어요']) } },
    )
    return () => { alive = false }
  }, [tab, queryKey, reloadKey])

  const switchTab = (t: Tab) => {
    const p = new URLSearchParams(params)
    if (t === 'SHIPPING') p.delete('tab'); else p.set('tab', t)
    p.delete('page')
    setParams(p)
  }

  const rows = data?.items ?? []
  const allChecked = rows.length > 0 && rows.every((r) => checked.has(r.deliveryNo))
  const toggleAll = () => setChecked(allChecked ? new Set() : new Set(rows.map((r) => r.deliveryNo)))
  const toggle = (no: string) => setChecked((s) => { const n = new Set(s); if (n.has(no)) n.delete(no); else n.add(no); return n })
  const selected = [...checked]

  const submit = async () => {
    setBusy(true)
    try {
      setResult({ title: '배송완료 처리', r: await deliver(selected, place, reason.trim()) })
      setDialog(false)
      setReason('')
      setPlace('')
      setReloadKey((k) => k + 1)
    } catch (e) {
      setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요'])
    } finally {
      setBusy(false)
    }
  }

  const resolve = async () => {
    if (!resolving) return
    setBusy(true)
    try {
      await resolveNotReceived(resolving.deliveryNo, resolveReason.trim())
      setResolving(null)
      setResolveReason('')
      setReloadKey((k) => k + 1)
    } catch (e) {
      setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요'])
    } finally {
      setBusy(false)
    }
  }

  const actions = tab === 'SHIPPING' && (
    <div className="order-actions">
      <button type="button" className="btn-dark" disabled={!canShip || busy || selected.length === 0}
        title={canShip ? '' : '최고 관리자·물류센터만 할 수 있어요'} onClick={() => setDialog(true)}>배송완료 처리</button>
      <span className="admin-muted">{selected.length > 0 ? `${selected.length}건 선택` : '배송을 골라 주세요'}</span>
    </div>
  )

  return (
    <section>
      <h1 className="admin-title">배송 중 관리</h1>
      <SearchPanel query={query} onSearch={setQuery} dateLabel="배송 시작일" keywordOptions={KEYWORDS} />

      <BulkResultBox result={result} onClose={() => setResult(null)} />
      {notice && <div className="form-ok"><p>{notice}</p><button type="button" className="btn-sub" onClick={() => setNotice(null)}>닫기</button></div>}
      {accident && (
        <AccidentDialog deliveryNo={accident} onClose={() => setAccident(null)}
          onDone={(m) => { setAccident(null); setNotice(m); setReloadKey((k) => k + 1) }} />
      )}
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      {dialog && (
        <div className="reason-dialog" role="dialog" aria-label="배송완료 처리">
          <strong>배송완료 처리 ({selected.length}건)</strong>
          <p className="admin-muted">택배사 조회 연동 전이라 관리자가 확인한 내용으로 기록해요(근거: 관리자 입력). 주문 상품이 배송 완료가 되고, 7일 뒤 자동 구매 확정 예정이에요.</p>
          <label>수령 장소 <select value={place} onChange={(e) => setPlace(e.target.value)}>
            {PLACES.map((p) => <option key={p.value} value={p.value}>{p.label}</option>)}
          </select></label>
          <textarea value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} placeholder="사유 (필수, 예: 택배사 조회 화면에서 배송 완료 확인)" autoFocus />
          <div className="reason-dialog-actions">
            <button type="button" className="btn-dark" disabled={busy || !reason.trim()} onClick={() => void submit()}>확인</button>
            <button type="button" className="btn-sub" onClick={() => setDialog(false)}>닫기</button>
          </div>
        </div>
      )}

      {resolving && (
        <div className="reason-dialog" role="dialog" aria-label="미수령 신고 처리">
          <strong>미수령 신고 처리 ({resolving.deliveryNo})</strong>
          {resolving.issueMemo && <p className="admin-muted">{resolving.issueMemo}</p>}
          {resolving.deliveryStatus === 'DELIVERED'
            ? <p className="admin-muted">택배사·고객에게 확인한 결과를 적어 주세요(예: 경비실에서 찾음). 신고가 닫히고, 자동 구매 확정은 지금부터 7일 뒤로 다시 잡혀요.</p>
            : <p className="admin-muted"><b>아직 배송 완료 전({STATUS[resolving.deliveryStatus]})이에요.</b> 택배사 확인 결과를 적어 주세요(예: 오늘 배송 출발 예정). 신고가 닫히고, 배송 완료 뒤 7일이 지나면 자동 확정돼요.</p>}
          <p className="admin-muted">같은 배송은 고객이 다시 신고할 수 없어요(고객센터로 안내). 분실이면 처리하지 말고 메모로 남겨 주세요(분실·재발송은 다음 단계).</p>
          <textarea value={resolveReason} maxLength={300} onChange={(e) => setResolveReason(e.target.value)} placeholder="처리 내용 (필수, 예: 고객 통화 - 경비실에서 찾음)" autoFocus />
          <div className="reason-dialog-actions">
            <button type="button" className="btn-dark" disabled={busy || !resolveReason.trim()} onClick={() => void resolve()}>처리</button>
            <button type="button" className="btn-sub" onClick={() => setResolving(null)}>닫기</button>
          </div>
        </div>
      )}

      <div className="order-tabs" role="tablist">
        <button type="button" role="tab" aria-selected={tab === 'SHIPPING'} className={tab === 'SHIPPING' ? 'on' : ''} onClick={() => switchTab('SHIPPING')}>배송 중</button>
        <button type="button" role="tab" aria-selected={tab === 'DELIVERED'} className={tab === 'DELIVERED' ? 'on' : ''} onClick={() => switchTab('DELIVERED')}>배송 완료</button>
        <button type="button" role="tab" aria-selected={tab === 'ISSUE'} className={tab === 'ISSUE' ? 'on' : ''} onClick={() => switchTab('ISSUE')}>점검 필요</button>
        <button type="button" role="tab" aria-selected={tab === 'ACCIDENT'} className={tab === 'ACCIDENT' ? 'on' : ''} onClick={() => switchTab('ACCIDENT')}>분실·반송</button>
      </div>

      <div className="order-list-head">
        {actions || <span />}
        <ListTools query={query} onChange={setQuery} sorts={SORTS} />
      </div>
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead>
            <tr>
              {tab === 'SHIPPING' && <th className="chk"><input type="checkbox" checked={allChecked} onChange={toggleAll} aria-label="모두 선택" /></th>}
              <th>주문일 / 주문번호</th>
              <th>주문자</th>
              <th>배송일 / 배송번호</th>
              <th>운송장 정보</th>
              <th>상품명</th>
              <th className="num">수량</th>
              <th>{tab === 'DELIVERED' ? '배송 완료' : '배송 상태'}</th>
              {tab === 'DELIVERED' && <th>구매 확정</th>}
              {tab === 'ISSUE' && <th>점검 사유</th>}
            </tr>
          </thead>
          <tbody>
            {data && rows.length === 0 && (
              <tr><td colSpan={8} className="admin-empty">{tab === 'SHIPPING' ? '배송 중인 주문이 없어요.' : tab === 'ISSUE' ? '점검할 배송이 없어요.' : tab === 'ACCIDENT' ? '분실·반송된 배송이 없어요.' : '배송 완료된 주문이 없어요.'}</td></tr>
            )}
            {rows.map((r) => (
              <tr key={r.deliveryNo} className={checked.has(r.deliveryNo) ? 'open' : ''}>
                {tab === 'SHIPPING' && (
                  <td className="chk"><input type="checkbox" checked={checked.has(r.deliveryNo)} onChange={() => toggle(r.deliveryNo)} aria-label={`${r.deliveryNo} 선택`} /></td>
                )}
                <td>{shortDt(r.orderedAt)}<br /><span className="mono">{r.orderNo}</span></td>
                <td>{r.ordererName}<br /><small className="admin-muted">→ {r.recipientName}</small></td>
                <td>{r.pickedUpAt ? shortDt(r.pickedUpAt) : <small className="admin-muted">집하 전{r.trackingRegisteredAt && ` · 송장 ${shortDt(r.trackingRegisteredAt)}`}</small>}<br /><span className="mono">{r.deliveryNo}</span>{SHIP_TYPE_LABEL[r.deliveryType] && <span className="type-badge">{SHIP_TYPE_LABEL[r.deliveryType]}</span>}
                  <br />{r.hasPhoto
                    ? <a href={packingPhotoUrl(r.shipmentNo)} target="_blank" rel="noreferrer" className="small-link"
                        title={r.photoDeleteDueDate ? `${r.photoDeleteDueDate.replaceAll('-', '.')} 파기 예정` : ''}>포장 사진</a>
                    : r.photoDestroyedAt && <small className="admin-muted">포장 사진 파기됨({r.photoDestroyedAt.slice(0, 10).replaceAll('-', '.')})</small>}
                </td>
                <td>{r.carrierName}<br /><span className="mono">{r.trackingNo}</span></td>
                <td>{r.orderName}</td>
                <td className="num">{r.quantity}</td>
                <td>
                  <span className={`ship-status ship-${r.deliveryStatus.toLowerCase()}`}>{STATUS[r.deliveryStatus]}</span>
                  {tab !== 'DELIVERED' && canAccident && (r.deliveryType === 'NORMAL' || r.deliveryType === 'RESEND') && (
                    <><br /><button type="button" className="btn-sub small" onClick={() => setAccident(r.deliveryNo)}>{tab === 'ACCIDENT' ? '사고 처리' : '분실·반송'}</button></>
                  )}
                  {r.deliveredAt && <><br /><small className="admin-muted">{shortDt(r.deliveredAt)} · {r.deliveredPlace ? PLACE_LABEL[r.deliveredPlace] : '수령 장소 모름'}</small></>}
                </td>
                {tab === 'ISSUE' && (
                  <td>
                    {r.issue && <span className={`issue-badge ${r.issue}`} title={ISSUE_HELP[r.issue]}>{ISSUE_LABEL[r.issue]}</span>}
                    {r.notReceivedReportedAt && <><br /><small className="admin-muted">{shortDt(r.notReceivedReportedAt)} 신고</small></>}
                    {r.issueMemo && <small className="admin-muted issue-memo">{r.issueMemo}</small>}
                    {r.issue === 'NOT_RECEIVED' && (
                      <button type="button" className="btn-sub" onClick={() => { setResolving(r); setResolveReason('') }}>신고 처리</button>
                    )}
                  </td>
                )}
                {tab === 'DELIVERED' && (
                  <td>
                    {r.confirmedCount > 0 && <span className="ship-status ship-delivered">확정 {r.confirmedCount}/{r.quantity}</span>}
                    {r.autoConfirmAt && <><br /><small className="admin-muted">{shortDt(r.autoConfirmAt)} 자동 확정 예정</small></>}
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {actions && <div className="order-list-head bottom">{actions}</div>}
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => setQuery({ page: p })} />}
    </section>
  )
}
