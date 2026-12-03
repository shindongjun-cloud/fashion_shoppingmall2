import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router'
import { fetchAccessLogs, type AccessLogRow, type Page } from '../api/admin'
import { ApiError } from '../api/auth'

// 개인정보 열람 기록 (최고 관리자만, 월 점검용). 고치거나 지울 수 없어요.
export default function AdminPrivacyLogsPage() {
  const [params, setParams] = useSearchParams()
  const page = Number(params.get('page') ?? '1') || 1
  const [data, setData] = useState<Page<AccessLogRow> | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let alive = true
    fetchAccessLogs(page).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) setError(e instanceof ApiError ? e.message : '기록을 불러오지 못했어요') },
    )
    return () => { alive = false }
  }, [page])

  return (
    <section>
      <h1 className="admin-title">개인정보 열람 기록</h1>
      <p className="admin-muted">관리자가 고객 개인정보를 볼 때마다 한 줄씩 남아요. 매달 사유가 맞는지 점검해요.</p>
      {error && <div className="form-error"><p>{error}</p></div>}
      {data && (
        <>
          <p className="admin-muted">{data.total.toLocaleString()}건</p>
          <div className="admin-table-wrap">
            <table className="admin-table">
              <thead>
                <tr><th>번호</th><th>일시</th><th>관리자</th><th>대상</th><th>본 항목</th><th>사유</th><th>접속 IP</th></tr>
              </thead>
              <tbody>
                {data.items.map((l) => (
                  <tr key={l.accessId}>
                    <td data-label="번호">{l.accessId}</td>
                    <td data-label="일시">{l.accessedAt.replace('T', ' ').slice(0, 19)}</td>
                    <td data-label="관리자">{l.adminName}<br /><span className="admin-muted">{l.adminEmail}</span></td>
                    <td data-label="대상">{l.targetRef}</td>
                    <td data-label="본 항목">{l.fields}</td>
                    <td data-label="사유">{l.reason}{l.reasonDetail ? ` · ${l.reasonDetail}` : ''}</td>
                    <td data-label="접속 IP">{l.ipMasked ?? '-'}</td>
                  </tr>
                ))}
                {data.items.length === 0 && <tr><td colSpan={7} className="admin-empty">아직 기록이 없어요</td></tr>}
              </tbody>
            </table>
          </div>
          {data.totalPages > 1 && (
            <div className="admin-pager">
              <button type="button" disabled={page <= 1} onClick={() => setParams({ page: String(page - 1) })}>이전</button>
              <span>{page} / {data.totalPages}</span>
              <button type="button" disabled={page >= data.totalPages} onClick={() => setParams({ page: String(page + 1) })}>다음</button>
            </div>
          )}
        </>
      )}
    </section>
  )
}
