import { useCallback, useEffect, useState } from 'react'
import { can } from '../api/admin'
import { useOutletContext } from 'react-router'
import { ApiError } from '../api/auth'
import { PRODUCT_EDIT_ROLES, createCategory, createColor, createSizeGroup, fetchMasters, renameCategory, type Masters } from '../api/adminProduct'
import type { AdminCtx } from './useAdmin'

// 상품 분류 관리 + 컬러·사이즈 그룹 (카페24 "상품 분류 관리·옵션 관리" 참고). 분류는 3단계, 상품은 맨 아래 분류에만 붙어요
export default function AdminCategoriesPage() {
  const { me } = useOutletContext<AdminCtx>()
  const canEdit = can(me, PRODUCT_EDIT_ROLES)
  const [m, setM] = useState<Masters | null>(null)
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [parent, setParent] = useState('')
  const [catCode, setCatCode] = useState('')
  const [catName, setCatName] = useState('')
  const [editing, setEditing] = useState<{ id: number; name: string; order: number } | null>(null)
  const [color, setColor] = useState({ code: '', name: '', hex: '#000000' })
  const [group, setGroup] = useState({ name: '', sizes: 'S, M, L, XL' })

  const load = useCallback(() => { fetchMasters().then(setM, () => setMsg({ ok: false, text: '불러오지 못했어요' })) }, [])
  useEffect(load, [load])
  const run = async (work: () => Promise<unknown>, ok: string) => {
    setBusy(true)
    setMsg(null)
    try { await work(); setMsg({ ok: true, text: ok }); load() }
    catch (e) { setMsg({ ok: false, text: e instanceof ApiError ? e.problems.join(' / ') : '저장하지 못했어요' }) }
    finally { setBusy(false) }
  }
  if (!m) return <p className="admin-muted">불러오는 중…</p>

  return (
    <section>
      <h1 className="admin-title">상품 분류 · 옵션 관리</h1>
      {msg && <p className={`work-note ${msg.ok ? 'ok' : 'bad'}`}>{msg.text}</p>}
      <div className="work-grid">
        <div className="form-card">
          <h2>상품 분류 <small className="admin-muted">3단계까지</small></h2>
          <table className="pick-table"><tbody>
            {m.categories.map((c) => (
              <tr key={c.id}>
                <td style={{ paddingLeft: 8 + c.depth * 18 }}>
                  {editing?.id === c.id
                    ? <span className="scan-form">
                        <input value={editing.name} onChange={(e) => setEditing({ ...editing, name: e.target.value })} />
                        <input type="number" value={editing.order} style={{ width: 60 }} onChange={(e) => setEditing({ ...editing, order: Number(e.target.value) })} />
                        <button type="button" className="btn-dark" disabled={busy} onClick={() => void run(async () => { await renameCategory(c.id, editing.name, editing.order); setEditing(null) }, '분류를 고쳤어요')}>저장</button>
                      </span>
                    : <>{c.depth > 0 && '└ '}{c.name} <small className="admin-muted mono">{c.code}</small></>}
                </td>
                <td className="num">{c.leaf ? `상품 ${c.productCount}` : ''}</td>
                <td>{canEdit && editing?.id !== c.id && <button type="button" className="btn-link" onClick={() => setEditing({ id: c.id, name: c.name, order: c.displayOrder })}>수정</button>}</td>
              </tr>
            ))}
          </tbody></table>
          {canEdit && (
            <div className="pack-form">
              <select value={parent} onChange={(e) => setParent(e.target.value)}>
                <option value="">최상위 분류로</option>
                {m.categories.filter((c) => c.depth < 2 && c.productCount === 0).map((c) => <option key={c.id} value={c.id}>{'　'.repeat(c.depth)}{c.name} 아래</option>)}
              </select>
              <div className="scan-form">
                <input value={catCode} onChange={(e) => setCatCode(e.target.value.toUpperCase())} placeholder="코드 (예: TOP-KNIT)" />
                <input value={catName} onChange={(e) => setCatName(e.target.value)} placeholder="이름 (예: 니트)" />
                <button type="button" className="btn-dark" disabled={busy || !catCode || !catName}
                  onClick={() => void run(async () => { await createCategory(parent ? Number(parent) : null, catCode, catName, 1); setCatCode(''); setCatName('') }, '분류를 만들었어요')}>분류 추가</button>
              </div>
              <small className="admin-muted">상품이 붙은 분류 아래에는 하위 분류를 만들 수 없어요.</small>
            </div>
          )}
        </div>

        <div className="form-card">
          <h2>컬러</h2>
          <div className="color-list">
            {m.colors.map((c) => <span key={c.id} className="color-chip"><span className="color-dot" style={{ background: c.extra ?? '#ccc' }} />{c.name} <small className="mono">{c.code}</small></span>)}
          </div>
          {canEdit && (
            <div className="scan-form">
              <input value={color.code} onChange={(e) => setColor({ ...color, code: e.target.value.toUpperCase() })} placeholder="코드 (BK)" style={{ width: 80 }} />
              <input value={color.name} onChange={(e) => setColor({ ...color, name: e.target.value })} placeholder="이름 (블랙)" />
              <input type="color" value={color.hex} onChange={(e) => setColor({ ...color, hex: e.target.value })} />
              <button type="button" className="btn-dark" disabled={busy || !color.code || !color.name}
                onClick={() => void run(async () => { await createColor(color.code, color.name, color.hex); setColor({ code: '', name: '', hex: '#000000' }) }, '컬러를 만들었어요')}>추가</button>
            </div>
          )}
        </div>

        <div className="form-card">
          <h2>사이즈 그룹</h2>
          <table className="pick-table"><tbody>
            {m.sizeGroups.map((g) => <tr key={g.id}><td>{g.name}</td><td>{g.extra}</td></tr>)}
          </tbody></table>
          {canEdit && (
            <div className="pack-form">
              <input value={group.name} onChange={(e) => setGroup({ ...group, name: e.target.value })} placeholder="그룹 이름 (예: 바지 인치)" />
              <input value={group.sizes} onChange={(e) => setGroup({ ...group, sizes: e.target.value })} placeholder="사이즈 (쉼표로: 28, 30, 32)" />
              <button type="button" className="btn-dark" disabled={busy || !group.name}
                onClick={() => void run(async () => { await createSizeGroup(group.name, group.sizes.split(',')); setGroup({ name: '', sizes: 'S, M, L, XL' }) }, '사이즈 그룹을 만들었어요')}>사이즈 그룹 추가</button>
            </div>
          )}
        </div>
      </div>
    </section>
  )
}
