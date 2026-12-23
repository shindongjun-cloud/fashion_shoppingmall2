import { useCallback, useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import { fetchUnrequested, linkUnrequested, registerUnrequested, type Unrequested } from '../api/adminOrder'
import { shortDt } from './orderQuery'

// 신청 없는 반품 (DL-82): 고객이 신청 없이 보낸 상자를 먼저 등록하고, 주문을 찾으면 연결해요.
// 연결하면 클레임(신청 없는 반품)이 생기고 도착 처리까지 돼서 아래 목록에서 보통 반품처럼 검수·판정·환불해요. 반품 배송비는 빼지 않아요(고객이 이미 냄)
export default function UnrequestedReturnsPanel({ canHandle, onLinked }: { canHandle: boolean; onLinked: () => void }) {
  const [rows, setRows] = useState<Unrequested[] | null>(null)
  const [open, setOpen] = useState(false)
  const [tracking, setTracking] = useState('')
  const [link, setLink] = useState<Record<string, { orderNo: string; seqs: string; memo: string }>>({})
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string[] | null>(null)
  const [busy, setBusy] = useState(false)

  const load = useCallback(() => { fetchUnrequested().then(setRows, () => setRows([])) }, [])
  useEffect(() => { load() }, [load])

  const run = async (fn: () => Promise<string>) => {
    setBusy(true)
    setError(null)
    setNotice(null)
    try { setNotice(await fn()); onLinked() } catch (e) { setError(e instanceof ApiError ? e.problems : ['처리하지 못했어요']) } finally { setBusy(false); load() }
  }
  const val = (no: string) => link[no] ?? { orderNo: '', seqs: '1', memo: '' }
  const set = (no: string, k: 'orderNo' | 'seqs' | 'memo', v: string) => setLink({ ...link, [no]: { ...val(no), [k]: v } })

  return (
    <div className="unrequested">
      <button type="button" className="btn-sub small" onClick={() => setOpen(!open)} aria-expanded={open}>
        신청 없는 반품 {rows && rows.length > 0 && <b>{rows.length}</b>} {open ? '닫기' : '열기'}
      </button>
      {open && <>
        <p className="admin-muted">신청 없이 반품 센터에 온 상자예요. 상자를 먼저 등록하고, 동봉 메모·보낸 사람으로 주문을 찾으면 연결해요.</p>
        {notice && <p className="welcome">{notice}</p>}
        {error && <div className="form-error">{error.map((p) => <p key={p}>{p}</p>)}</div>}
        <div className="pack-form">
          <input aria-label="받은 상자 송장번호" placeholder="받은 상자 송장번호 (없으면 비워요)" value={tracking} onChange={(e) => setTracking(e.target.value)} maxLength={30} />
          <button type="button" className="btn-sub small" disabled={!canHandle || busy}
            onClick={() => void run(async () => { const r = await registerUnrequested('', tracking.trim()); setTracking(''); return r.message })}>상자 등록</button>
        </div>
        <div className="admin-table-wrap">
          <table className="admin-table order-table">
            <thead><tr><th>회수번호</th><th>받은 때</th><th>송장</th><th>주문 연결</th></tr></thead>
            <tbody>
              {rows && rows.length === 0 && <tr><td colSpan={4} className="admin-empty">주문을 기다리는 상자가 없어요.</td></tr>}
              {rows?.map((r) => (
                <tr key={r.returnShipmentNo}>
                  <td className="mono" data-label="회수번호">{r.returnShipmentNo}</td>
                  <td data-label="받은 때">{shortDt(r.receivedAt)}</td>
                  <td data-label="송장">{r.trackingNo ? <span className="mono">{r.trackingNo}</span> : '-'}</td>
                  <td data-label="주문 연결">
                    <span className="refund-work-exec">
                      <input aria-label="주문번호" placeholder="주문번호" value={val(r.returnShipmentNo).orderNo} onChange={(e) => set(r.returnShipmentNo, 'orderNo', e.target.value)} />
                      <input aria-label="상품 순번" placeholder="상품 순번 (예: 1,2)" value={val(r.returnShipmentNo).seqs} onChange={(e) => set(r.returnShipmentNo, 'seqs', e.target.value)} />
                      <input aria-label="찾은 근거" placeholder="찾은 근거 (필수)" value={val(r.returnShipmentNo).memo} onChange={(e) => set(r.returnShipmentNo, 'memo', e.target.value)} />
                      <button type="button" className="btn-sub small" disabled={!canHandle || busy || !val(r.returnShipmentNo).orderNo.trim() || !val(r.returnShipmentNo).memo.trim()}
                        onClick={() => void run(async () => {
                          const v = val(r.returnShipmentNo)
                          const seqs = v.seqs.split(/[,\s]+/).map(Number).filter((n) => Number.isInteger(n) && n > 0)
                          return (await linkUnrequested(r.returnShipmentNo, v.orderNo.trim(), seqs, v.memo.trim())).message
                        })}>연결</button>
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </>}
    </div>
  )
}
