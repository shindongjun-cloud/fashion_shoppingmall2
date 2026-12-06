import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { ApiError } from '../api/auth'
import {
  PRODUCT_STATUS_LABEL, SALE_STATUS_LABEL, addColor, addMedia, cancelPrice, confirmPrice, createProduct, draftPrice, fetchMasters,
  fetchProduct, removeMedia, saveMeasurements, saveNotices, setColorStatus, setSale, setSkuStatus, updateProduct,
  type Masters, type ProductDetail, type ProductForm,
} from '../api/adminProduct'
import { won } from './orderQuery'

const EMPTY: ProductForm = {
  productCode: '', productName: '', categoryId: null, seasonYear: null, seasonTerm: null, sizeGroupId: null, noticeCategory: 'CLOTHING',
  description: '', maxOrderQuantity: 5, returnLimitReason: '',
}

// 상품 등록·수정 (카페24 "상품 등록 - 일반 등록" 참고). 등록 = 기본 정보 → 저장하면 작성 중 상품이 생기고 나머지(옵션·사진·실측·고시·가격)를 채워 판매 시작
export default function AdminProductEditPage() {
  const { code } = useParams()
  const isNew = !code || code === 'new'
  const navigate = useNavigate()
  const [masters, setMasters] = useState<Masters | null>(null)
  const [d, setD] = useState<ProductDetail | null>(null)
  const [form, setForm] = useState<ProductForm>(EMPTY)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)

  const load = useCallback(() => {
    if (isNew || !code) return
    fetchProduct(code).then((x) => {
      setD(x)
      setForm({ productName: x.productName, categoryId: x.categoryId, seasonYear: x.seasonYear, seasonTerm: x.seasonTerm, description: x.description ?? '',
        maxOrderQuantity: x.maxOrderQuantity, returnLimitReason: x.returnLimitReason ?? '' })
    }, (e) => setMsg({ ok: false, text: e instanceof ApiError ? e.message : '불러오지 못했어요' }))
  }, [code, isNew])
  useEffect(() => { fetchMasters().then(setMasters, () => {}) }, [])
  useEffect(load, [load])

  const run = async (work: () => Promise<unknown>, ok: string) => {
    setBusy(true)
    setMsg(null)
    try { await work(); setMsg({ ok: true, text: ok }); load() }
    catch (e) { setMsg({ ok: false, text: (e instanceof ApiError ? e.problems : ['저장하지 못했어요']).join(' / ') }) }
    finally { setBusy(false) }
  }

  if (!masters) return <p className="admin-muted">불러오는 중…</p>
  const editable = isNew || !!d?.canEdit
  const leafCats = masters.categories.filter((c) => c.leaf)
  const set = (patch: Partial<ProductForm>) => setForm({ ...form, ...patch })

  return (
    <section className="product-edit">
      <p><Link to="/admin/products">← 상품 목록</Link></p>
      <div className="title-row">
        <h1 className="admin-title">{isNew ? '상품 등록' : <>상품 수정 <span className="mono">{d?.productCode}</span></>}</h1>
        {d && <span className={`ship-status prod-${d.status.toLowerCase()}`}>{PRODUCT_STATUS_LABEL[d.status]}</span>}
      </div>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}

      {/* 1. 기본 정보 */}
      <div className="form-card">
        <h2>기본 정보</h2>
        <div className="form-grid">
          {isNew && <label>상품 코드 *<input value={form.productCode ?? ''} onChange={(e) => set({ productCode: e.target.value.toUpperCase() })} placeholder="예: TS-2026-001 (영문 대문자·숫자·-)" /></label>}
          <label>상품명 *<input value={form.productName} maxLength={200} onChange={(e) => set({ productName: e.target.value })} /></label>
          <label>상품 분류 *{d && d.status !== 'DRAFT' && <small className="admin-muted"> (판매 시작 뒤에는 못 바꿔요)</small>}
            <select value={form.categoryId ?? ''} disabled={!!d && d.status !== 'DRAFT'} onChange={(e) => set({ categoryId: e.target.value ? Number(e.target.value) : null })}>
              <option value="">고르세요 (맨 아래 분류만)</option>
              {leafCats.map((c) => <option key={c.id} value={c.id}>{masters.categories.filter((x) => x.id === c.parentId).map((x) => x.name + ' > ')}{c.name}</option>)}
            </select>
          </label>
          {isNew && <label>사이즈 그룹 *
            <select value={form.sizeGroupId ?? ''} onChange={(e) => set({ sizeGroupId: e.target.value ? Number(e.target.value) : null })}>
              <option value="">고르세요</option>
              {masters.sizeGroups.map((g) => <option key={g.id} value={g.id}>{g.name} ({g.extra})</option>)}
            </select>
          </label>}
          {isNew && <label>상품정보제공고시 품목 *
            <select value={form.noticeCategory} onChange={(e) => set({ noticeCategory: e.target.value })}>
              {masters.noticeCategories.map((n) => <option key={n.code} value={n.code}>{n.name}</option>)}
            </select>
          </label>}
          <label>시즌
            <div className="inline-fields">
              <input type="number" min={2000} max={2100} value={form.seasonYear ?? ''} placeholder="연도"
                onChange={(e) => set({ seasonYear: e.target.value ? Number(e.target.value) : null })} />
              <select value={form.seasonTerm ?? ''} onChange={(e) => set({ seasonTerm: e.target.value || null })}>
                <option value="">없음</option><option value="SS">봄·여름</option><option value="FW">가을·겨울</option>
              </select>
            </div>
          </label>
          <label>1회 최대 주문 수량<input type="number" min={1} max={99} value={form.maxOrderQuantity} onChange={(e) => set({ maxOrderQuantity: Number(e.target.value) })} /></label>
          <label>교환·반품 제한 사유 <small className="admin-muted">(비우면 교환·반품 가능)</small>
            <input value={form.returnLimitReason} maxLength={500} onChange={(e) => set({ returnLimitReason: e.target.value })} placeholder="예: 속옷류 위생상 교환·반품 불가" /></label>
          <label className="wide">상품 설명<textarea value={form.description} onChange={(e) => set({ description: e.target.value })} rows={5} /></label>
        </div>
        {d && <p className="admin-muted">사이즈 그룹 {d.sizeGroupName} ({d.sizes.map((s) => s.name).join(', ')}) · 고시 품목 {masters.noticeCategories.find((n) => n.code === d.noticeCategory)?.name}</p>}
        {editable && (
          <button type="button" className="btn-dark" disabled={busy} onClick={() => {
            if (isNew) {
              setBusy(true)
              setMsg(null)
              createProduct(form).then((r) => navigate(`/admin/products/${encodeURIComponent(r.productCode)}`, { replace: true }),
                (e) => setMsg({ ok: false, text: (e instanceof ApiError ? e.problems : ['저장하지 못했어요']).join(' / ') })).finally(() => setBusy(false))
            } else void run(() => updateProduct(d!.productCode, form), '기본 정보를 저장했어요')
          }}>{isNew ? '저장하고 옵션 넣기' : '기본 정보 저장'}</button>
        )}
      </div>

      {d && <>
        <SalePanel d={d} busy={busy} run={run} />
        <ColorsPanel d={d} masters={masters} busy={busy} run={run} />
        <MediaPanel d={d} busy={busy} run={run} />
        <MeasurePanel d={d} masters={masters} busy={busy} run={run} />
        <NoticePanel d={d} busy={busy} run={run} />
        <PricePanel d={d} busy={busy} run={run} />
      </>}
    </section>
  )
}

type PanelProps = { d: ProductDetail; busy: boolean; run: (work: () => Promise<unknown>, ok: string) => Promise<void> }

function SalePanel({ d, busy, run }: PanelProps) {
  return (
    <div className="form-card">
      <h2>판매 상태</h2>
      <p>{PRODUCT_STATUS_LABEL[d.status]}{d.saleStartAt && ` · ${d.saleStartAt.slice(0, 16).replace('T', ' ')} 판매 시작`}</p>
      {d.gateProblems.length > 0 && d.status !== 'ON_SALE' && (
        <div className="gate-box"><b>판매를 시작하려면</b><ul>{d.gateProblems.map((p) => <li key={p}>{p}</li>)}</ul></div>
      )}
      {d.canEdit && (
        <div className="reason-dialog-actions">
          {d.status !== 'ON_SALE' && d.status !== 'ENDED' && <button type="button" className="btn-dark" disabled={busy || d.gateProblems.length > 0}
            onClick={() => void run(() => setSale(d.productCode, 'OPEN'), '판매를 시작했어요. 쇼핑몰에 보여요')}>판매 시작</button>}
          {d.status === 'ON_SALE' && <button type="button" className="btn-sub" disabled={busy}
            onClick={() => void run(() => setSale(d.productCode, 'PAUSE'), '일시 중지했어요. 쇼핑몰에서 빠져요')}>일시 중지</button>}
          {d.status !== 'ENDED' && d.status !== 'DRAFT' && <button type="button" className="btn-sub" disabled={busy}
            onClick={() => { if (confirm('판매를 종료할까요? 다시 판매하려면 새 상품으로 등록해요.')) void run(() => setSale(d.productCode, 'END'), '판매를 종료했어요') }}>판매 종료</button>}
        </div>
      )}
    </div>
  )
}

function ColorsPanel({ d, masters, busy, run }: PanelProps & { masters: Masters }) {
  const [colorId, setColorId] = useState('')
  const used = new Set(d.colors.map((c) => c.colorId))
  return (
    <div className="form-card">
      <h2>옵션 (컬러 × 사이즈 = SKU)</h2>
      <table className="admin-table">
        <thead><tr><th>컬러</th><th>SKU 코드</th><th>사이즈</th><th>상태</th><th className="num">실재고</th><th className="num">예약</th><th className="num">판매 가능</th><th /></tr></thead>
        <tbody>
          {d.colors.length === 0 && <tr><td colSpan={8} className="admin-empty">컬러를 넣으면 사이즈마다 SKU가 생겨요.</td></tr>}
          {d.colors.flatMap((c) => c.skus.map((k, i) => (
            <tr key={k.skuId}>
              {i === 0 && <td rowSpan={c.skus.length}>
                <span className="color-dot" style={{ background: c.colorHex }} /> {c.colorName}<br />
                <small className="admin-muted">{SALE_STATUS_LABEL[c.status]}</small>
                {d.canEdit && <><br /><select value={c.status} disabled={busy} onChange={(e) => void run(() => setColorStatus(d.productCode, c.productColorId, e.target.value), '컬러 상태를 바꿨어요')}>
                  {Object.entries(SALE_STATUS_LABEL).map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                </select></>}
              </td>}
              <td className="mono">{k.skuCode}</td>
              <td>{k.sizeName}</td>
              <td>{d.canEdit
                ? <select value={k.status} disabled={busy} onChange={(e) => void run(() => setSkuStatus(d.productCode, k.skuId, e.target.value), 'SKU 상태를 바꿨어요')}>
                    {Object.entries(SALE_STATUS_LABEL).map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                  </select>
                : SALE_STATUS_LABEL[k.status]}</td>
              <td className="num">{k.stock}</td>
              <td className="num">{k.reserved}</td>
              <td className="num">{k.available <= 0 ? <b className="fault-seller">품절</b> : k.available}</td>
              <td>{i === 0 && <Link to={`/admin/inventory?keyword=${encodeURIComponent(d.productCode)}`}>재고</Link>}</td>
            </tr>
          )))}
        </tbody>
      </table>
      {d.canEdit && (
        <div className="scan-form">
          <select value={colorId} onChange={(e) => setColorId(e.target.value)}>
            <option value="">컬러 고르기</option>
            {masters.colors.filter((c) => !used.has(c.id)).map((c) => <option key={c.id} value={c.id}>{c.name} ({c.code})</option>)}
          </select>
          <button type="button" className="btn-dark" disabled={busy || !colorId}
            onClick={() => void run(async () => { await addColor(d.productCode, Number(colorId)); setColorId('') }, '컬러와 SKU를 만들었어요')}>컬러 추가</button>
          <Link to="/admin/categories" className="small-link">컬러·사이즈 그룹 관리</Link>
        </div>
      )}
    </div>
  )
}

function MediaPanel({ d, busy, run }: PanelProps) {
  const [pc, setPc] = useState<string>(d.colors[0] ? String(d.colors[0].productColorId) : '')
  const [url, setUrl] = useState('')
  const [alt, setAlt] = useState('')
  const groups = [...d.colors.map((c) => ({ id: c.productColorId as number | null, name: c.colorName })), { id: null, name: '공통' }]
  return (
    <div className="form-card">
      <h2>사진 <small className="admin-muted">컬러마다 1번 = 대표 사진</small></h2>
      {groups.map((g) => {
        const list = d.media.filter((m) => m.productColorId === g.id)
        if (list.length === 0 && g.id === null) return null
        return (
          <div key={String(g.id)} className="media-group">
            <b>{g.name}</b>
            <div className="media-list">
              {list.length === 0 && <small className="fault-seller">대표 사진이 없어요</small>}
              {list.map((m) => (
                <figure key={m.seq}>
                  <img src={m.url} alt={m.alt} />
                  <figcaption>{m.displayOrder === 1 ? '대표' : `${m.displayOrder}번`}
                    {d.canEdit && <> · <button type="button" className="btn-link" disabled={busy}
                      onClick={() => void run(() => removeMedia(d.productCode, m.seq), '사진을 지웠어요')}>삭제</button></>}</figcaption>
                </figure>
              ))}
            </div>
          </div>
        )
      })}
      {d.canEdit && (
        <div className="scan-form">
          <select value={pc} onChange={(e) => setPc(e.target.value)}>
            {d.colors.map((c) => <option key={c.productColorId} value={c.productColorId}>{c.colorName}</option>)}
            <option value="">공통</option>
          </select>
          <input value={url} onChange={(e) => setUrl(e.target.value)} placeholder="사진 주소 (https://… 또는 /products/…)" />
          <input value={alt} onChange={(e) => setAlt(e.target.value)} placeholder="사진 설명 (예: 블랙 반팔티 정면)" />
          <button type="button" className="btn-dark" disabled={busy || !url.trim() || !alt.trim()}
            onClick={() => void run(async () => { await addMedia(d.productCode, pc ? Number(pc) : null, url.trim(), alt.trim()); setUrl(''); setAlt('') }, '사진을 넣었어요')}>사진 추가</button>
        </div>
      )}
    </div>
  )
}

function MeasurePanel({ d, masters, busy, run }: PanelProps & { masters: Masters }) {
  const init = () => {
    const v: Record<string, Record<number, string>> = {}
    for (const m of d.measurements) (v[m.itemCode] ??= {})[m.sizeId] = String(m.value)
    return v
  }
  const [values, setValues] = useState<Record<string, Record<number, string>>>(init)
  const [items, setItems] = useState<string[]>(() => {
    const used = [...new Set(d.measurements.map((m) => m.itemCode))]
    return used.length ? used : ['LENGTH', 'SHOULDER', 'CHEST', 'SLEEVE']
  })
  const name = (c: string) => masters.measurementItems.find((m) => m.code === c)?.name ?? c
  const save = () => {
    const out: Record<string, Record<number, number | null>> = {}
    for (const it of items) {
      out[it] = {}
      for (const s of d.sizes) {
        const raw = values[it]?.[s.sizeId] ?? ''
        out[it][s.sizeId] = raw.trim() === '' ? null : Number(raw)
      }
    }
    return saveMeasurements(d.productCode, out)
  }
  return (
    <div className="form-card">
      <h2>실측 사이즈 (cm)</h2>
      <table className="admin-table measure-table">
        <thead><tr><th>항목</th>{d.sizes.map((s) => <th key={s.sizeId}>{s.name}</th>)}</tr></thead>
        <tbody>
          {items.map((it) => (
            <tr key={it}>
              <td>{name(it)}</td>
              {d.sizes.map((s) => (
                <td key={s.sizeId}><input type="number" step="0.5" disabled={!d.canEdit} value={values[it]?.[s.sizeId] ?? ''}
                  onChange={(e) => setValues({ ...values, [it]: { ...(values[it] ?? {}), [s.sizeId]: e.target.value } })} /></td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
      {d.canEdit && (
        <div className="scan-form">
          <select value="" onChange={(e) => e.target.value && setItems([...items, e.target.value])}>
            <option value="">항목 추가</option>
            {masters.measurementItems.filter((m) => !items.includes(m.code)).map((m) => <option key={m.code} value={m.code}>{m.name}</option>)}
          </select>
          <button type="button" className="btn-dark" disabled={busy} onClick={() => void run(save, '실측을 저장했어요')}>실측 저장</button>
        </div>
      )}
    </div>
  )
}

function NoticePanel({ d, busy, run }: PanelProps) {
  const [values, setValues] = useState<Record<number, string>>(() => Object.fromEntries(d.notices.map((n) => [n.lawItemNo, n.value ?? ''])))
  return (
    <div className="form-card">
      <h2>상품정보제공고시</h2>
      <div className="form-grid">
        {d.notices.map((n) => (
          <label key={n.lawItemNo}>{n.lawItemNo}. {n.name}{n.required && ' *'}
            <input disabled={!d.canEdit} value={values[n.lawItemNo] ?? ''} maxLength={1000} onChange={(e) => setValues({ ...values, [n.lawItemNo]: e.target.value })} />
          </label>
        ))}
      </div>
      {d.canEdit && <button type="button" className="btn-dark" disabled={busy} onClick={() => void run(() => saveNotices(d.productCode, values), '고시를 저장했어요')}>고시 저장</button>}
    </div>
  )
}

function PricePanel({ d, busy, run }: PanelProps) {
  const [price, setPrice] = useState('')
  const [start, setStart] = useState('')
  const [reason, setReason] = useState('')
  const draft = d.prices.find((p) => p.status === 'DRAFT')
  return (
    <div className="form-card">
      <h2>판매가 <small className="admin-muted">올린 사람과 다른 관리자가 확정해야 적용돼요</small></h2>
      <table className="admin-table">
        <thead><tr><th>적용 시작</th><th className="num">판매가</th><th>사유</th><th>상태</th><th>올린 사람</th><th>확정한 사람</th></tr></thead>
        <tbody>
          {d.prices.length === 0 && <tr><td colSpan={6} className="admin-empty">가격이 없어요.</td></tr>}
          {d.prices.map((p) => (
            <tr key={p.startAt + p.status} className={p.current ? 'row-open' : ''}>
              <td>{p.startAt.slice(0, 16).replace('T', ' ')}</td>
              <td className="num">{won(p.listPrice)}</td>
              <td>{p.reason}</td>
              <td>{p.current ? <b>지금 적용 중</b> : ({ DRAFT: '확정 대기', CONFIRMED: '확정', CANCELED: '취소' } as Record<string, string>)[p.status]}</td>
              <td>{p.createdBy ?? '-'}</td>
              <td>{p.confirmedBy ?? '-'}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {d.canEdit && draft && (
        <div className="reason-dialog-actions">
          <button type="button" className="btn-dark" disabled={busy} onClick={() => void run(() => confirmPrice(d.productCode), '가격을 확정했어요')}>{won(draft.listPrice)} 확정</button>
          <button type="button" className="btn-sub" disabled={busy} onClick={() => void run(() => cancelPrice(d.productCode), '올린 가격을 취소했어요')}>취소</button>
        </div>
      )}
      {d.canEdit && !draft && (
        <div className="scan-form">
          <input type="number" min={10} step={10} value={price} onChange={(e) => setPrice(e.target.value)} placeholder="판매가 (10원 단위)" />
          <input type="datetime-local" value={start} onChange={(e) => setStart(e.target.value)} title="비우면 확정하는 즉시" />
          <input value={reason} onChange={(e) => setReason(e.target.value)} placeholder="사유 (예: 첫 출시, 시즌 인하)" />
          <button type="button" className="btn-dark" disabled={busy || !price || !reason.trim()}
            onClick={() => void run(async () => { await draftPrice(d.productCode, Number(price), start ? start + ':00' : null, reason.trim()); setPrice(''); setReason('') },
              '가격을 올렸어요. 다른 관리자가 확정하면 적용돼요')}>가격 올리기</button>
        </div>
      )}
    </div>
  )
}
