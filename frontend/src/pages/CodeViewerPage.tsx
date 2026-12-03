import { useEffect, useState } from 'react'
import { fetchCodes, fetchGroups, type Code, type CodeGroup } from '../api/commonCode'

// 연결 확인 화면: 리액트 → 스프링 → MySQL 이 이어지는지 보여 줘요.
// 그룹을 고르면 그 그룹의 공통 코드를 표로 보여 줘요.
export default function CodeViewerPage() {
  const [groups, setGroups] = useState<CodeGroup[]>([])
  const [selected, setSelected] = useState('ORDER_STATUS')
  const [codes, setCodes] = useState<Code[]>([])
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    fetchGroups()
      .then(setGroups)
      .catch((e: Error) => setError(`코드 그룹을 못 불러왔어요: ${e.message} (백엔드가 켜져 있나요?)`))
  }, [])

  useEffect(() => {
    let ignore = false // 빠르게 바꿀 때 늦게 온 옛 응답이 덮어쓰지 않게
    fetchCodes(selected)
      .then((list) => { if (!ignore) { setCodes(list); setError(null) } })
      .catch((e: Error) => { if (!ignore) setError(`코드를 못 불러왔어요: ${e.message}`) })
    return () => { ignore = true }
  }, [selected])

  const current = groups.find((g) => g.codeGroupId === selected)

  return (
    <main className="page">
      <h1>패션몰 · 연결 확인</h1>
      <p className="hint">화면(React) → 서버(Spring Boot) → DB(MySQL)가 이어져 있으면 아래 표가 채워져요.</p>

      <label className="picker">
        코드 그룹 ({groups.length}개)
        <select value={selected} onChange={(e) => setSelected(e.target.value)}>
          {groups.map((g) => (
            <option key={g.codeGroupId} value={g.codeGroupId}>
              [{g.domainType}] {g.codeGroupName} ({g.codeGroupId})
            </option>
          ))}
        </select>
      </label>
      {current?.description && <p className="hint">{current.description}</p>}

      {error && <p className="error">{error}</p>}

      <div className="table-wrap">
      <table>
        <thead>
          <tr>
            <th>순서</th>
            <th>코드ID</th>
            <th>관리자 화면 이름</th>
            <th>고객 화면 이름</th>
            <th>설정 값</th>
            <th>설명</th>
          </tr>
        </thead>
        <tbody>
          {codes.map((c) => (
            <tr key={c.codeId}>
              <td>{c.displayOrder}</td>
              <td><code>{c.codeId}</code></td>
              <td>{c.adminCodeName}</td>
              <td>{c.customerCodeName ?? '—'}</td>
              <td>{c.settingValue ?? '—'}</td>
              <td>{c.description ?? ''}</td>
            </tr>
          ))}
        </tbody>
      </table>
      </div>
    </main>
  )
}
