import { Fragment, useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import type { Page } from '../api/admin'
import {
  CHANNEL_LABEL, MEMO_TYPE_LABEL, addOrderMemo, doneOrderMemo, fetchAdminOrderDetail, fetchAllOrders,
  type AdminOrderDetail, type AllOrderRow,
} from '../api/adminOrder'
import { CLAIM_ITEM_STATUS, CLAIM_STATUS } from '../api/claim'
import { ITEM_STATUS_LABEL, ORDER_STATUS_LABEL, REFUND_STATUS_LABEL } from '../api/order'
import { ListTools, Pager, SearchPanel } from './orderUi'
import { ORDER_KEYWORDS, shortDt, useOrderQuery, won } from './orderQuery'

const TABS = [
  { value: 'ALL', label: '전체' },
  { value: 'PENDING', label: '입금 전(결제 대기)' },
  { value: 'PAID', label: '배송 전' },
  { value: 'SHIPPING', label: '배송 중' },
  { value: 'DELIVERED', label: '배송 완료' },
  { value: 'CONFIRMED', label: '구매 확정' },
  { value: 'CANCELED', label: '취소' },
  { value: 'CLAIM', label: '반품·교환 진행' },
]
const SORTS = [
  { value: 'ORDERED_DESC', label: '주문일 역순' },
  { value: 'PAID_DESC', label: '결제일 역순' },
  { value: 'AMOUNT_DESC', label: '결제 금액 큰 순' },
]
const PAY_METHOD: Record<string, string> = { CARD: '카드', EASY_PAY: '간편결제' }
const PAY_STATUS: Record<string, string> = {
  DONE: '결제 완료', PARTIAL_CANCELED: '부분 취소', CANCELED: '전체 취소', IN_PROGRESS: '결제 중', UNKNOWN: '확인 필요', FAILED: '실패',
  ABORTED: '포기', EXPIRED: '만료',
}
const SHIP_TYPE: Record<string, string> = { NORMAL: '일반', EXCHANGE: '교환품', RETURN_BOUNCE: '반송', RESEND: '재발송' }

// 전체 주문 조회 (카페24 "전체 주문 조회" 참고): 주문마다 미배송·배송중·배송완료·취소·교환·반품 개수. 줄을 누르면 주문 상세
export default function AdminAllOrdersPage() {
  const [params, setParams] = useSearchParams()
  const [query, setQuery] = useOrderQuery()
  const status = params.get('status') ?? 'ALL'
  const [data, setData] = useState<Page<AllOrderRow> | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [open, setOpen] = useState<string | null>(null)
  const queryKey = JSON.stringify(query)

  useEffect(() => {
    let alive = true
    fetchAllOrders(status, JSON.parse(queryKey)).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.problems : ['목록을 불러오지 못했어요']) } },
    )
    return () => { alive = false }
  }, [status, queryKey])

  const switchTab = (s: string) => {
    const p = new URLSearchParams(params)
    if (s === 'ALL') p.delete('status'); else p.set('status', s)
    p.delete('page')
    setParams(p)
    setOpen(null)
  }
  const rows = data?.items ?? []
  const n = (v: number) => (v > 0 ? <b>{v}</b> : <span className="admin-muted">0</span>)

  return (
    <section>
      <h1 className="admin-title">전체 주문 조회</h1>
      <SearchPanel query={query} onSearch={setQuery} dateLabel="주문일" keywordOptions={ORDER_KEYWORDS} />
      <div className="order-tabs" role="tablist">
        {TABS.map((t) => (
          <button key={t.value} type="button" role="tab" aria-selected={status === t.value} className={status === t.value ? 'on' : ''}
            onClick={() => switchTab(t.value)}>{t.label}</button>
        ))}
      </div>
      <ListTools query={query} onChange={setQuery} sorts={SORTS} />
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead>
            <tr>
              <th>주문일(결제일)</th>
              <th>주문번호</th>
              <th>주문자</th>
              <th>상품명</th>
              <th className="num">총 상품 금액</th>
              <th className="num">실결제 금액</th>
              <th>결제 수단 / 상태</th>
              <th className="num">미배송</th>
              <th className="num">배송중</th>
              <th className="num">배송완료</th>
              <th className="num">취소</th>
              <th className="num">교환</th>
              <th className="num">반품</th>
              <th>메모</th>
            </tr>
          </thead>
          <tbody>
            {data && rows.length === 0 && <tr><td colSpan={14} className="admin-empty">검색된 주문이 없어요.</td></tr>}
            {rows.map((r) => (
              <Fragment key={r.orderNo}>
                <tr className={open === r.orderNo ? 'row-open' : ''} onClick={() => setOpen(open === r.orderNo ? null : r.orderNo)} style={{ cursor: 'pointer' }}>
                  <td>{shortDt(r.orderedAt)}{r.paidAt && <><br /><small className="admin-muted">({shortDt(r.paidAt)})</small></>}</td>
                  <td><button type="button" className="btn-link mono">{r.orderNo}</button><br /><small className="admin-muted">{ORDER_STATUS_LABEL[r.orderStatus] ?? r.orderStatus}</small></td>
                  <td>{r.ordererName}</td>
                  <td>{r.orderName}</td>
                  <td className="num">{won(r.itemsTotal)}</td>
                  <td className="num">{won(r.finalAmount)}</td>
                  <td>{PAY_METHOD[r.paymentMethod ?? ''] ?? '-'}<br /><small className="admin-muted">{PAY_STATUS[r.paymentStatus ?? ''] ?? ''}</small></td>
                  <td className="num">{n(r.notShipped)}</td>
                  <td className="num">{n(r.shipping)}</td>
                  <td className="num">{n(r.delivered + r.confirmed)}</td>
                  <td className="num">{n(r.canceled)}</td>
                  <td className="num">{n(r.exchanged)}</td>
                  <td className="num">{n(r.returned)}{r.openClaims > 0 && <><br /><small className="fault-seller">진행 {r.openClaims}</small></>}</td>
                  <td>{r.openMemos > 0 ? <span className="ship-status">처리 필요 {r.openMemos}</span> : '-'}</td>
                </tr>
                {open === r.orderNo && <tr className="work-row"><td colSpan={14}><OrderDetailPanel orderNo={r.orderNo} /></td></tr>}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => setQuery({ page: p })} />}
    </section>
  )
}

function OrderDetailPanel({ orderNo }: { orderNo: string }) {
  const [d, setD] = useState<AdminOrderDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [memoType, setMemoType] = useState('INQUIRY')
  const [channel, setChannel] = useState('PHONE')
  const [content, setContent] = useState('')
  const [busy, setBusy] = useState(false)
  const load = () => fetchAdminOrderDetail(orderNo).then(setD, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요'))
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { void load() }, [orderNo])
  if (error) return <p className="form-error">{error}</p>
  if (!d) return <p className="admin-muted">불러오는 중…</p>

  const act = async (work: () => Promise<unknown>) => {
    setBusy(true)
    setError(null)
    try { await work(); await load() } catch (e) { setError(e instanceof ApiError ? e.message : '저장하지 못했어요') } finally { setBusy(false) }
  }

  return (
    <div className="work-panel">
      <div className="work-grid">
        <div className="work-step">
          <h3>주문 상품 <small>{d.items.length}개</small></h3>
          <table className="pick-table"><tbody>
            {d.items.map((i) => (
              <tr key={i.seq}>
                <td>{i.seq}</td>
                <td>{i.productName}<br /><small className="admin-muted">{i.colorName} / {i.sizeName} · <span className="mono">{i.skuCode}</span></small></td>
                <td className="num">{won(i.paymentAmount)}{i.salePrice !== i.paymentAmount && <><br /><small className="admin-muted">판매 {won(i.salePrice)}</small></>}</td>
                <td><span className="ship-status">{ITEM_STATUS_LABEL[i.status] ?? i.status}</span>
                  {i.autoConfirmAt && i.status === 'DELIVERED' && <><br /><small className="admin-muted">자동 확정 {shortDt(i.autoConfirmAt)}</small></>}</td>
              </tr>
            ))}
          </tbody></table>
          <p className="admin-muted">주문자 {d.ordererName} · {d.ordererPhone} / 받는 분 {d.recipientName} · {d.recipientPhone} · 우편번호 {d.zipCode}</p>
          <p className="admin-muted">개인정보 원문은 <Link to="/admin/customers">고객</Link> 화면의 열람(기록 남음)으로 봐요.</p>
        </div>
        <div className="work-step">
          <h3>결제 · 환불</h3>
          <table className="pick-table"><tbody>
            <tr><td>상품 금액</td><td className="num">{won(d.itemsTotal)}</td></tr>
            {d.couponDiscount > 0 && <tr><td>쿠폰 할인</td><td className="num">−{won(d.couponDiscount)}</td></tr>}
            {d.pointUsed > 0 && <tr><td>적립금 사용</td><td className="num">−{won(d.pointUsed)}</td></tr>}
            <tr><td>배송비</td><td className="num">{won(d.shippingFee + d.surchargeFee - d.shippingDiscount)}</td></tr>
            <tr><td><b>실결제</b></td><td className="num"><b>{won(d.finalAmount)}</b></td></tr>
          </tbody></table>
          {d.payments.map((p) => (
            <p key={p.pgOrderNo} className="admin-muted">{PAY_METHOD[p.method] ?? p.method} · {PAY_STATUS[p.status] ?? p.status} · 취소 {won(p.canceledTotal)} · 남은 {won(p.cancelable)}
              {p.failMessage && ` · ${p.failMessage}`}</p>
          ))}
          {d.refunds.map((r) => (
            <p key={r.refundNo}>환불 <span className="mono">{r.refundNo}</span> · {REFUND_STATUS_LABEL[r.status] ?? r.status} · {won(r.total)}</p>
          ))}
          <h3>출고 · 배송</h3>
          {d.shipments.length === 0 && <p className="admin-muted">출고 전이에요.</p>}
          {d.shipments.map((s) => (
            <p key={s.shipmentNo}><span className="mono">{s.shipmentNo}</span> {SHIP_TYPE[s.type] !== '일반' && <span className="type-badge">{SHIP_TYPE[s.type]}</span>}
              {' '}· {s.status}{s.trackingNo && <> · 송장 <span className="mono">{s.trackingNo}</span></>}{s.deliveredAt && ` · ${shortDt(s.deliveredAt)} 배송 완료`}</p>
          ))}
          {d.claims.length > 0 && <h3>클레임</h3>}
          {d.claims.map((c) => (
            <p key={c.claimNo}><span className="mono">{c.claimNo}</span> · {CLAIM_STATUS[c.status] ?? c.status} · {c.reasonName ?? ''}
              <br /><small className="admin-muted">{c.lines.map((l) => `${l.productName}: ${CLAIM_ITEM_STATUS[l.status] ?? l.status}`).join(' / ')}</small>
              {c.claimType === 'RETURN_EXCHANGE' && <> · <Link to={`/admin/${c.lines.some((l) => l.action === 'EXCHANGE') ? 'exchanges' : 'returns'}?keyword=${c.claimNo}`}>처리 화면</Link></>}
            </p>
          ))}
        </div>
        <div className="work-step">
          <h3>관리자 메모 <small>상담 기록</small></h3>
          <div className="pack-form">
            <div className="scan-form">
              <select value={memoType} onChange={(e) => setMemoType(e.target.value)}>
                {['INQUIRY', 'COMPLAINT', 'DELIVERY_ISSUE', 'FRAUD_SUSPECT', 'ETC'].map((t) => <option key={t} value={t}>{MEMO_TYPE_LABEL[t]}</option>)}
              </select>
              <select value={channel} onChange={(e) => setChannel(e.target.value)}>
                {Object.entries(CHANNEL_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
              </select>
            </div>
            <textarea value={content} maxLength={2000} onChange={(e) => setContent(e.target.value)} placeholder="상담 내용 (3년 보관 뒤 파기)" />
            <button type="button" className="btn-dark" disabled={busy || !content.trim()}
              onClick={() => void act(async () => { await addOrderMemo(orderNo, memoType, channel, content.trim()); setContent('') })}>메모 남기기</button>
          </div>
          {d.memos.map((m) => (
            <div key={m.seq} className="claim-item-box">
              <p><span className="ship-status">{MEMO_TYPE_LABEL[m.type] ?? m.type}</span> <small className="admin-muted">{CHANNEL_LABEL[m.channel]} · {m.writer} · {shortDt(m.createdAt)}</small></p>
              <p>{m.content ?? <span className="admin-muted">(파기됨)</span>}</p>
              {m.status === 'NEEDED'
                ? <button type="button" className="btn-link" disabled={busy} onClick={() => void act(() => doneOrderMemo(orderNo, m.seq))}>처리 완료로</button>
                : <small className="admin-muted">처리 완료 · {m.processor} · {m.processedAt && shortDt(m.processedAt)}</small>}
            </div>
          ))}
        </div>
      </div>
      <details className="claim-history">
        <summary>상품 상태 이력 {d.history.length}건</summary>
        <table className="pick-table"><tbody>
          {d.history.map((h, i) => (
            <tr key={i}>
              <td className="mono">{shortDt(h.at)}</td>
              <td>상품 {h.seq}</td>
              <td>{h.before ? ITEM_STATUS_LABEL[h.before] ?? h.before : '-'} → {ITEM_STATUS_LABEL[h.after] ?? h.after}</td>
              <td>{h.reasonType}{h.reason && ` · ${h.reason}`}</td>
              <td>{h.by}</td>
            </tr>
          ))}
        </tbody></table>
      </details>
    </div>
  )
}
