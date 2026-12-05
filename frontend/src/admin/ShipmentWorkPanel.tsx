import { useEffect, useRef, useState, type FormEvent } from 'react'
import { ApiError } from '../api/auth'
import {
  fetchShipmentWork, manualPick, packShipment, packingPhotoUrl, registerTracking, repack, scanBarcode, type PickItem, type ShipmentWork,
} from '../api/adminOrder'
import { ReasonDialog } from './orderUi'
import { shortDt } from './orderQuery'

const BOXES = [
  { value: 'XS', label: '극소' },
  { value: 'S', label: '소' },
  { value: 'M', label: '중' },
  { value: 'L', label: '대' },
]
const BOX_LABEL: Record<string, string> = Object.fromEntries(BOXES.map((b) => [b.value, b.label]))

type Note = { ok: boolean; text: string } | null

/**
 * 출고 1건 작업 (배송 대기 화면에서 줄을 펼쳐서): 피킹(바코드) → 포장(상자·사진) → 송장.
 * 바코드 스캐너는 키보드처럼 입력하고 Enter를 보내서, 입력칸 하나로 연달아 찍을 수 있어요.
 */
export default function ShipmentWorkPanel({ shipmentNo, canShip, onChanged }: {
  shipmentNo: string
  canShip: boolean
  onChanged: () => void
}) {
  const [work, setWork] = useState<ShipmentWork | null>(null)
  const [reloadKey, setReloadKey] = useState(0)
  const [note, setNote] = useState<Note>(null)
  const [busy, setBusy] = useState(false)
  const [barcode, setBarcode] = useState('')
  const [manualFor, setManualFor] = useState<PickItem | null>(null)
  const [repacking, setRepacking] = useState(false)
  const [box, setBox] = useState('S')
  const [photo, setPhoto] = useState<File | null>(null)
  const [tracking, setTracking] = useState('')
  const scanRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    let alive = true
    fetchShipmentWork(shipmentNo).then(
      (w) => { if (alive) { setWork(w); setTracking(w.trackingNo ?? '') } },
      (e) => { if (alive) setNote({ ok: false, text: e instanceof ApiError ? e.message : '불러오지 못했어요' }) },
    )
    return () => { alive = false }
  }, [shipmentNo, reloadKey])

  /** 서버 작업 하나: 성공하면 안내 + 다시 불러오기 + 목록 갱신 */
  const act = async (job: () => Promise<string>) => {
    setBusy(true)
    try {
      setNote({ ok: true, text: await job() })
      setReloadKey((k) => k + 1)
      onChanged()
    } catch (e) {
      setNote({ ok: false, text: e instanceof ApiError ? e.message : '처리하지 못했어요' })
    } finally {
      setBusy(false)
    }
  }

  const scan = (e: FormEvent) => {
    e.preventDefault()
    const code = barcode.trim()
    if (!code) return
    setBarcode('')
    void act(async () => {
      const r = await scanBarcode(shipmentNo, code)
      return `✓ ${r.skuCode} 피킹 (${r.picked}/${r.total})`
    }).then(() => scanRef.current?.focus())
  }

  if (!work) return <div className="work-panel">{note ? <p className="form-error">{note.text}</p> : <p className="admin-muted">불러오는 중…</p>}</div>

  const picked = work.items.filter((i) => i.pickedAt).length
  const allPicked = picked === work.items.length
  const canPick = canShip && (work.status === 'INSTRUCTED' || work.status === 'PICKING')
  const canTrack = canShip && work.deliveryStatus === 'WAITING' && work.status !== 'SHIPPED' && work.status !== 'CANCELED'

  return (
    <div className="work-panel">
      {note && <p className={note.ok ? 'work-note ok' : 'work-note bad'} role="status">{note.text}</p>}
      {manualFor && (
        <ReasonDialog title={`수동 입력: ${manualFor.skuCode}`} busy={busy}
          help="바코드가 훼손돼 찍을 수 없을 때만 써요. 사유가 기록돼요."
          onCancel={() => setManualFor(null)}
          onSubmit={(reason) => {
            const item = manualFor
            setManualFor(null)
            void act(async () => {
              const r = await manualPick(shipmentNo, item.seq, reason)
              return `✓ ${r.skuCode} 수동 입력 (${r.picked}/${r.total})`
            })
          }} />
      )}
      {repacking && (
        <ReasonDialog title="재포장" busy={busy}
          help="포장 완료 → 피킹 중으로 돌아가요. 사진·상자 크기를 다시 넣어야 하고, 사유는 주문 메모로 남아요."
          onCancel={() => setRepacking(false)}
          onSubmit={(reason) => {
            setRepacking(false)
            void act(async () => { await repack(shipmentNo, reason); return '재포장으로 돌렸어요. 다시 포장해 주세요' })
          }} />
      )}

      <div className="work-grid">
        {/* 1. 피킹 */}
        <div className="work-step">
          <h3>① 피킹 <small>{picked}/{work.items.length}</small></h3>
          {canPick && (
            <form className="scan-form" onSubmit={scan}>
              <input ref={scanRef} value={barcode} onChange={(e) => setBarcode(e.target.value)} placeholder="바코드(SKU 코드)를 찍어 주세요"
                autoFocus disabled={busy} aria-label="바코드" />
              <button type="submit" className="btn-dark" disabled={busy || !barcode.trim()}>확인</button>
            </form>
          )}
          <table className="pick-table">
            <tbody>
              {work.items.map((it) => (
                <tr key={it.seq} className={it.pickedAt ? 'done' : ''}>
                  <td>{it.productName}<br /><small className="admin-muted">{it.colorName} / {it.sizeName} · {it.locationName}</small></td>
                  <td className="mono">{it.skuCode}</td>
                  <td>
                    {it.pickedAt
                      ? <span title={it.manualReason ?? ''}>✓ {shortDt(it.pickedAt)}{it.pickType === 'MANUAL' && <small> 수동</small>}</span>
                      : canPick && <button type="button" className="btn-link" onClick={() => setManualFor(it)}>수동 입력</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        {/* 2. 포장 */}
        <div className="work-step">
          <h3>② 포장</h3>
          {work.status === 'PACKED' || work.status === 'SHIPPED' ? (
            <>
              <p>상자 <b>{BOX_LABEL[work.boxSize ?? ''] ?? '-'}</b> · {work.packedAt && shortDt(work.packedAt)}</p>
              {work.hasPhoto && (
                <a href={packingPhotoUrl(work.shipmentNo)} target="_blank" rel="noreferrer">
                  <img className="pack-photo" src={`${packingPhotoUrl(work.shipmentNo)}?v=${work.packedAt ?? ''}`} alt="포장 사진" />
                </a>
              )}
              {canShip && work.status === 'PACKED' && (
                <button type="button" className="btn-sub" disabled={busy} onClick={() => setRepacking(true)}>재포장</button>
              )}
            </>
          ) : !allPicked ? (
            <p className="admin-muted">모든 상품을 피킹하면 포장할 수 있어요.</p>
          ) : canShip && (
            <form className="pack-form" onSubmit={(e) => {
              e.preventDefault()
              if (!photo) return
              void act(async () => { await packShipment(shipmentNo, box, photo); setPhoto(null); return '포장 완료' })
            }}>
              <label>상자 크기
                <select value={box} onChange={(e) => setBox(e.target.value)}>
                  {BOXES.map((b) => <option key={b.value} value={b.value}>{b.label}</option>)}
                </select>
              </label>
              <label>봉하기 직전 사진
                <input type="file" accept="image/jpeg,image/png,image/webp" capture="environment"
                  onChange={(e) => setPhoto(e.target.files?.[0] ?? null)} />
              </label>
              <small className="admin-muted">사진은 반품 때 원래 상태를 확인하는 근거예요. 출고 뒤 4개월 보관해요.</small>
              <button type="submit" className="btn-dark" disabled={busy || !photo}>포장 완료</button>
            </form>
          )}
        </div>

        {/* 3. 송장 */}
        <div className="work-step">
          <h3>③ 송장</h3>
          <p className="admin-muted">{work.carrierName ?? 'CJ대한통운'} · 배송번호 <span className="mono">{work.deliveryNo ?? '-'}</span></p>
          {work.addressChanged && <p className="work-note bad">송장 입력 뒤 배송지가 바뀌었어요. 새 주소로 송장을 다시 출력해 번호를 다시 넣어 주세요.</p>}
          {canTrack ? (
            <form className="scan-form" onSubmit={(e) => {
              e.preventDefault()
              void act(async () => { await registerTracking(shipmentNo, tracking.trim()); return '송장번호를 저장했어요' })
            }}>
              <input value={tracking} onChange={(e) => setTracking(e.target.value)} placeholder="송장번호 (숫자·-)" inputMode="numeric" aria-label="송장번호" />
              <button type="submit" className="btn-dark" disabled={busy || !tracking.trim() || (tracking.trim() === work.trackingNo && !work.addressChanged)}>저장</button>
            </form>
          ) : (
            <p className="mono">{work.trackingNo ?? '-'}</p>
          )}
          <small className="admin-muted">포장 완료 + 송장이 있으면 목록에서 [배송중 처리]로 택배 집하를 기록해요. 이때 재고가 빠져요.</small>
        </div>
      </div>
    </div>
  )
}
