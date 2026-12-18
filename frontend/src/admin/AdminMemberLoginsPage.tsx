import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { fetchMemberLogins, type LoginRow, type Page } from '../api/admin'
import { ApiError } from '../api/auth'
import { daysAgo } from './orderQuery'
import { Pager } from './orderUi'
import { LOGIN_TYPE } from './loginType'
import { ListHead, PeriodField, SearchBox, SearchRow } from './searchUi'

const STATUS: Record<string, string> = { ACTIVE: '로그인 중', ENDED: '로그아웃·만료', REVOKED: '강제 종료' }

// 회원 접속 관리 (카페24 "회원 접속 관리" 참고): 로그인 기록(세션). 끝난 기록은 3개월 보관(C-100, 검증 필요)
// IP는 가린 값만 저장해요. IP 차단·부정 의심 로그인 탭은 설계에 없어서 뺐어요
export default function AdminMemberLoginsPage() {
  const [params, setParams] = useSearchParams()
  const today = daysAgo(0)
  const [f, setF] = useState({ memberId: params.get('memberId') ?? '', ip: params.get('ip') ?? '', from: params.get('from') ?? daysAgo(6), to: params.get('to') ?? today })
  const [data, setData] = useState<Page<LoginRow> | null>(null)
  const [error, setError] = useState<string | null>(null)
  const key = params.toString()

  useEffect(() => {
    const p = Object.fromEntries(new URLSearchParams(key))
    fetchMemberLogins({ from: daysAgo(6), to: daysAgo(0), ...p }).then((d) => { setData(d); setError(null) },
      (e) => { setData(null); setError(e instanceof ApiError ? e.message : '불러오지 못했어요') })
  }, [key])

  const apply = (over: Record<string, string> = {}) => {
    const next: Record<string, string> = {}
    Object.entries({ ...f, memberId: f.memberId.replace(/\D/g, ''), ...over }).forEach(([k, v]) => { if (v) next[k] = v })
    setParams(next)
  }

  return (
    <section>
      <h1 className="admin-title">회원 접속 관리</h1>
      <SearchBox onSearch={() => apply()} onReset={() => { setF({ memberId: '', ip: '', from: daysAgo(6), to: today }); setParams({}) }}>
        <SearchRow label="회원번호"><input className="short" value={f.memberId} onChange={(e) => setF({ ...f, memberId: e.target.value })} placeholder="#12" /></SearchRow>
        <SearchRow label="IP" help="가린 값의 앞부분 (예: 121.134)"><input className="short" value={f.ip} onChange={(e) => setF({ ...f, ip: e.target.value })} /></SearchRow>
        <SearchRow label="기간" help="최대 3개월 (그보다 오래된 기록은 지워져요)">
          <PeriodField from={f.from} to={f.to} onChange={(a, b) => setF({ ...f, from: a, to: b })} />
        </SearchRow>
      </SearchBox>
      {error && <div className="form-error"><p>{error}</p></div>}
      <ListHead total={data?.total ?? null} />
      <div className="admin-table-wrap">
        <table className="admin-table">
          <thead><tr><th>로그인 시각</th><th>회원번호</th><th>이름</th><th>이메일</th><th>로그인 수단</th><th>IP (가림)</th><th>로그인 유지</th><th>상태</th></tr></thead>
          <tbody>
            {data?.items.map((r) => (
              <tr key={r.sessionId}>
                <td data-label="로그인 시각">{r.at.slice(0, 16).replace('T', ' ')}</td>
                <td data-label="회원번호"><Link to={`/admin/customers?q=${r.memberId}`}>#{r.memberId}</Link></td>
                <td data-label="이름">{r.name ?? '-'}</td>
                <td data-label="이메일">{r.email ?? '-'}</td>
                <td data-label="로그인 수단">{LOGIN_TYPE[r.loginType ?? ''] ?? r.loginType ?? '-'}</td>
                <td data-label="IP" className="mono">{r.ipMasked ?? '-'}</td>
                <td data-label="로그인 유지">{r.remember ? '예' : '-'}</td>
                <td data-label="상태">{STATUS[r.status] ?? r.status}</td>
              </tr>
            ))}
            {data && data.items.length === 0 && <tr><td colSpan={8} className="admin-empty">검색된 회원 로그인 내역이 없어요</td></tr>}
          </tbody>
        </table>
      </div>
      {data && <Pager page={data.page} totalPages={data.totalPages} onGo={(p) => apply({ page: String(p) })} />}
    </section>
  )
}
