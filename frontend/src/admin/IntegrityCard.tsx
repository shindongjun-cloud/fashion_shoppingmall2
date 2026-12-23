import { useEffect, useState } from 'react'
import { ApiError } from '../api/auth'
import { fetchIntegrity, runIntegrity, type IntegrityReport } from '../api/integrity'

/**
 * 데이터 점검 카드 (메인 대시보드, 최고 관리자만).
 * 설계에서 "점검"으로 정한 규칙을 매일 새벽 5시에 확인해요. 어긋난 것만 펼쳐 보여 주고, 정상은 개수만 보여요
 */
export default function IntegrityCard() {
  const [r, setR] = useState<IntegrityReport | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [open, setOpen] = useState(false)

  useEffect(() => {
    fetchIntegrity().then(setR, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요'))
  }, [])

  const rerun = () => {
    setBusy(true)
    runIntegrity().then((x) => { setR(x); setError(null) }, (e) => setError(e instanceof ApiError ? e.message : '점검하지 못했어요'))
      .finally(() => setBusy(false))
  }

  const bad = r ? r.items.filter((i) => i.count > 0 || i.error) : []
  const ok = r ? r.items.filter((i) => i.count === 0 && !i.error) : []
  const at = r ? r.checkedAt.replace('T', ' ').slice(0, 16) : ''

  return (
    <div className="todo-card integrity-card">
      <h2>
        데이터 점검
        <small>{r ? `${at} 기준 · ${r.total}개 중 ${r.problems ? `어긋남 ${r.problems}개` : '모두 정상'}${r.errors ? ` · 오류 ${r.errors}개` : ''}` : error ? '불러오지 못했어요' : '불러오는 중'}</small>
        <button type="button" className="btn-sub small integrity-run" onClick={rerun} disabled={busy}>{busy ? '점검 중…' : '지금 다시 점검'}</button>
      </h2>
      {error && <p className="form-error" role="alert">{error}</p>}
      {r && bad.length === 0 && <p className="admin-muted">설계 규칙에 어긋난 데이터가 없어요.</p>}
      {bad.length > 0 && (
        <table className="integrity-table">
          <thead><tr><th>규칙</th><th>영역</th><th>내용</th><th className="num">건수</th><th>예시</th></tr></thead>
          <tbody>
            {bad.map((i, k) => (
              <tr key={i.id + k} className={i.error ? 'err' : ''}>
                <td className="rid">{i.id}</td>
                <td>{i.area}</td>
                <td>{i.title}</td>
                <td className="num">{i.error ? '오류' : i.count.toLocaleString('ko-KR')}</td>
                <td className="ex">{i.error ?? i.samples.join(', ')}{i.count > i.samples.length && !i.error ? ' …' : ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {r && (
        <details className="integrity-ok" open={open} onToggle={(e) => setOpen((e.target as HTMLDetailsElement).open)}>
          <summary>정상인 점검 {ok.length}개 보기</summary>
          <ul>{ok.map((i, k) => <li key={i.id + k}><b>{i.id}</b> {i.title}</li>)}</ul>
        </details>
      )}
      <p className="admin-muted viz-note">앱과 DB가 먼저 막는 규칙이 대부분이에요. 이 카드는 그래도 어긋난 데이터가 생겼는지 보는 두 번째 확인이에요. 예시에는 번호만 보여요.</p>
    </div>
  )
}
