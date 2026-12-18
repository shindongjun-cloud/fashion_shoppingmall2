import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { fetchMemberOverview, type MemberOverview } from '../api/admin'
import { ApiError } from '../api/auth'
import { shortDt } from './orderQuery'
import { loginTypes } from './loginType'

// 고객 현황 (카페24 "고객관리" 대시보드 참고): 신규·방문·탈퇴·전체 + 최근 가입 회원
// 방문 = 그날 로그인한 회원 수(중복 제외). 등급·휴면은 설계에서 뺐어요
export default function AdminCustomerOverviewPage() {
  const [d, setD] = useState<MemberOverview | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => { fetchMemberOverview().then(setD, (e) => setError(e instanceof ApiError ? e.message : '불러오지 못했어요')) }, [])

  const cell = (n: number | undefined, to?: string) => (
    <td className="num">{to ? <Link to={to} className="big-num">{n ?? '-'}</Link> : <span className="big-num">{n ?? '-'}</span>} 명</td>
  )

  return (
    <section>
      <h1 className="admin-title">고객 현황</h1>
      {error && <div className="form-error"><p>{error}</p></div>}
      <div className="todo-card">
        <h2>회원 현황 <small>방문 = 그날 로그인한 회원 수</small></h2>
        <table className="sales-table member-table">
          <thead><tr><th>구분</th><th>신규 회원</th><th>방문 회원</th><th>탈퇴 회원</th></tr></thead>
          <tbody>
            <tr className="hl"><td>오늘</td>{cell(d?.todayJoined, '/admin/customers')}{cell(d?.todayVisited, '/admin/customers/logins')}{cell(d?.todayWithdrawn, '/admin/withdrawals')}</tr>
            <tr><td>이번 달</td>{cell(d?.monthJoined)}{cell(d?.monthVisited)}{cell(d?.monthWithdrawn)}</tr>
          </tbody>
        </table>
        <div className="todo-grid" style={{ marginTop: 14 }}>
          <Link to="/admin/customers" className="todo-tile"><span>전체 회원</span><b>{d?.total ?? '-'}</b></Link>
          <Link to="/admin/customers?status=ACTIVE" className="todo-tile"><span>정상</span><b>{d?.active ?? '-'}</b></Link>
          <Link to="/admin/customers?status=SUSPENDED" className={d?.suspended ? 'todo-tile alert' : 'todo-tile'}><span>이용 정지</span><b>{d?.suspended ?? '-'}</b></Link>
          <Link to="/admin/withdrawals" className="todo-tile"><span>탈퇴 신청(유예 중)</span><b>{d?.withdrawRequested ?? '-'}</b></Link>
        </div>
      </div>

      <div className="todo-card">
        <h2>최근 가입 회원 <small>10명</small></h2>
        <div className="admin-table-wrap flat">
          <table className="admin-table">
            <thead><tr><th>가입 일시</th><th>회원번호</th><th>이름</th><th>이메일</th><th>로그인</th><th></th></tr></thead>
            <tbody>
              {d?.recent.map((r) => (
                <tr key={r.memberId}>
                  <td data-label="가입 일시">{shortDt(r.joinedAt)}</td>
                  <td data-label="회원번호">#{r.memberId}</td>
                  <td data-label="이름">{r.name ?? '-'}</td>
                  <td data-label="이메일">{r.email ?? '-'}</td>
                  <td data-label="로그인">{loginTypes(r.loginTypes)}</td>
                  <td><Link className="btn-sub small" to={`/admin/customers?q=${r.memberId}`}>회원 정보</Link></td>
                </tr>
              ))}
              {d && d.recent.length === 0 && <tr><td colSpan={6} className="admin-empty">가입한 회원이 없어요.</td></tr>}
            </tbody>
          </table>
        </div>
      </div>
      <p className="admin-muted">이름·이메일은 가린 값이에요. 전체 값은 회원 정보 조회에서 사유를 남기고 열람해요(열람 기록이 남아요).</p>
    </section>
  )
}
