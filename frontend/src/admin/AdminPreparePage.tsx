import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import type { Page } from '../api/admin'
import { fetchPrepare, holdOrders, instructOrders, releaseOrders, type BulkResult, type PrepareRow } from '../api/adminOrder'
import { BulkResultBox, DueBadge, ListTools, Pager, ReasonDialog, SearchPanel } from './orderUi'
import { ORDER_KEYWORDS, shortDt, useOrderQuery, won } from './orderQuery'
import { useAdmin } from './useAdmin'
import { PaymentCancelDialog } from './PaymentCancelDialog'
import { CANCEL_ROLES } from '../api/adminOrder'

const SHIP_ROLES = ['SUPER', 'WAREHOUSE']
const SORTS = [
  { value: 'SHIP_DUE', label: '출고 기한 빠른 순' },
  { value: 'PAID_ASC', label: '결제일 오래된 순' },
  { value: 'PAID_DESC', label: '결제일 최근 순' },
]

// 배송 준비중 관리 (카페24 같은 이름 화면 참고): 결제 완료 주문 → [출고 지시] → 배송 대기
// 탭: 출고 대기 / 배송 보류. 목록에는 가린 이름만 (내려받기·수령자 원문 보기 없음)
export default function AdminPreparePage() {
  const { me } = useAdmin()
  const canShip = SHIP_ROLES.includes(me?.roleCode ?? '')
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'HOLD' ? 'HOLD' : 'PREPARE'
  const [query, setQuery] = useOrderQuery()
  const [data, setData] = useState<Page<PrepareRow> | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [checked, setChecked] = useState<Set<string>>(new Set())
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<{ title: string; r: BulkResult } | null>(null)
  const [holding, setHolding] = useState(false)
  const [canceling, setCanceling] = useState(false)
  const canCancel = CANCEL_ROLES.includes(me?.roleCode ?? '')
  const [counts, setCounts] = useState<{ PREPARE?: number; HOLD?: number }>({})

  const [reloadKey, setReloadKey] = useState(0)   // 처리 뒤 목록 다시 불러오기
  const queryKey = JSON.stringify(query)

  useEffect(() => {
    let alive = true
    const q = JSON.parse(queryKey)
    const other = tab === 'PREPARE' ? 'HOLD' : 'PREPARE'
    fetchPrepare(tab, q).then(
      (d) => {
        if (!alive) return
        setData(d); setChecked(new Set()); setError(null)
        setCounts((c) => ({ ...c, [tab]: d.total }))
      },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.problems : ['목록을 불러오지 못했어요']) } },
    )
    // 다른 탭 건수도 (탭 옆 숫자)
    fetchPrepare(other, { ...q, page: 1, size: 20 }).then((o) => { if (alive) setCounts((c) => ({ ...c, [other]: o.total })) }, () => {})
    return () => { alive = false }
  }, [tab, queryKey, reloadKey])

  const switchTab = (t: 'PREPARE' | 'HOLD') => {
    const p = new URLSearchParams(params)
    if (t === 'HOLD') p.set('tab', 'HOLD'); else p.delete('tab')
    p.delete('page')
    setParams(p)
    setResult(null)
  }

  const rows = data?.items ?? []
  const allChecked = rows.length > 0 && rows.every((r) => checked.has(r.orderNo))
  const toggleAll = () => setChecked(allChecked ? new Set() : new Set(rows.map((r) => r.orderNo)))
  const toggle = (no: string) => setChecked((s) => { const n = new Set(s); if (n.has(no)) n.delete(no); else n.add(no); return n })

  const run = async (title: string, fn: () => Promise<BulkResult>) => {
    setBusy(true)
    try {
      setResult({ title, r: await fn() })
      setChecked(new Set())
      setReloadKey((k) => k + 1)
    } catch (e) {
      setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요'])
    } finally {
      setBusy(false)
    }
  }
  const selected = [...checked]

  const actions = (
    <div className="order-actions">
      {tab === 'PREPARE' ? (
        <>
          <button type="button" className="btn-dark" disabled={!canShip || busy || selected.length === 0}
            title={canShip ? '' : '최고 관리자·물류센터만 할 수 있어요'}
            onClick={() => { if (confirm(`${selected.length}건을 출고 지시할까요?`)) run('출고 지시', () => instructOrders(selected)) }}>
            출고 지시
          </button>
          <button type="button" className="btn-sub" disabled={busy || selected.length === 0} onClick={() => setHolding(true)}>배송 보류 처리</button>
        </>
      ) : (
        <button type="button" className="btn-dark" disabled={busy || selected.length === 0}
          onClick={() => run('보류 해제', () => releaseOrders(selected))}>보류 해제</button>
      )}
      <button type="button" className="btn-sub" disabled={!canCancel || busy || selected.length !== 1}
        title={canCancel ? '주문 1건을 골라 결제를 전액 취소(환불)해요' : '최고 관리자·고객센터만 할 수 있어요'}
        onClick={() => setCanceling(true)}>결제 취소</button>
      <span className="admin-muted">{selected.length > 0 ? `${selected.length}건 선택` : '주문을 골라 주세요'}</span>
    </div>
  )

  return (
    <section>
      <h1 className="admin-title">배송 준비중 관리</h1>
      <SearchPanel query={query} onSearch={setQuery} dateLabel="결제일" keywordOptions={ORDER_KEYWORDS} />

      <div className="order-tabs" role="tablist">
        <button type="button" role="tab" aria-selected={tab === 'PREPARE'} className={tab === 'PREPARE' ? 'on' : ''} onClick={() => switchTab('PREPARE')}>
          출고 대기 <b>{counts.PREPARE ?? ''}</b>
        </button>
        <button type="button" role="tab" aria-selected={tab === 'HOLD'} className={tab === 'HOLD' ? 'on' : ''} onClick={() => switchTab('HOLD')}>
          배송 보류 <b>{counts.HOLD ?? ''}</b>
        </button>
      </div>

      <BulkResultBox result={result} onClose={() => setResult(null)} />
      {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
      {canceling && selected.length === 1 && (
        <PaymentCancelDialog orderNo={selected[0]} amount={data?.items.find((r) => r.orderNo === selected[0])?.finalAmount}
          onClose={() => setCanceling(false)} onDone={() => setReloadKey((k) => k + 1)} />
      )}
      {holding && (
        <ReasonDialog title={`배송 보류 (${selected.length}건)`} busy={busy}
          help="보류 중인 주문은 출고 지시할 수 없어요. 사유는 주문 관리자 메모(출고 보류)로 남고, 고치지 않아요."
          onCancel={() => setHolding(false)}
          onSubmit={(reason) => { setHolding(false); run('배송 보류', () => holdOrders(selected, reason)) }} />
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
              <th>결제일<br /><small>(주문일)</small></th>
              <th>주문번호</th>
              <th>주문자</th>
              <th>수령자</th>
              <th>상품명</th>
              <th className="num">수량</th>
              <th className="num">총 실결제금액</th>
              <th>출고 기한</th>
              {tab === 'HOLD' && <th>보류 사유</th>}
            </tr>
          </thead>
          <tbody>
            {data && rows.length === 0 && (
              <tr><td colSpan={tab === 'HOLD' ? 10 : 9} className="admin-empty">
                {tab === 'HOLD' ? '배송 보류 중인 주문이 없어요.' : '출고를 기다리는 주문이 없어요.'}
              </td></tr>
            )}
            {rows.map((r) => (
              <tr key={r.orderNo} className={checked.has(r.orderNo) ? 'open' : ''}>
                <td className="chk"><input type="checkbox" checked={checked.has(r.orderNo)} onChange={() => toggle(r.orderNo)} aria-label={`${r.orderNo} 선택`} /></td>
                <td>{shortDt(r.paidAt)}<br /><small className="admin-muted">{shortDt(r.orderedAt)}</small></td>
                <td className="mono">{r.orderNo}</td>
                <td>{r.ordererName}</td>
                <td>{r.recipientName}</td>
                <td>{r.orderName}</td>
                <td className="num">{r.quantity}</td>
                <td className="num">{won(r.finalAmount)}</td>
                <td><DueBadge due={r.shipDueDate} /></td>
                {tab === 'HOLD' && <td>{r.holdReason}{r.holdAt && <><br /><small className="admin-muted">{shortDt(r.holdAt)}</small></>}</td>}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="order-list-head bottom">{actions}</div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => setQuery({ page: p })} />}
      <p className="admin-muted">
        출고 지시 = 상자(출고)를 만들고 주문 상품을 "상품 준비 중"으로 바꿔요. 재고는 택배 집하 때 줄어요.
        주문 하나는 상자 하나예요(묶음배송 없음). 출고 기한은 결제일 + 3영업일이에요.
      </p>
    </section>
  )
}
