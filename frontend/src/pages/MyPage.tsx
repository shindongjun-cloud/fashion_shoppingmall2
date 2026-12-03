import { useState } from 'react'
import { Navigate, useLocation, useNavigate } from 'react-router'
import { useAuth } from '../auth/AuthContext'

// 내 정보: 개인정보는 가린 값만 보여 줘요 (전체 값은 서버도 화면에 보내지 않아요)
export default function MyPage() {
  const { me, signOut } = useAuth()
  const location = useLocation()
  const navigate = useNavigate()
  const [busy, setBusy] = useState(false)
  const welcome = (location.state as { welcome?: boolean } | null)?.welcome

  if (me === undefined) return <p className="empty">확인 중…</p>
  if (me === null) return <Navigate to="/login?next=/my" replace />

  const out = async () => {
    setBusy(true)
    try {
      navigate('/', { replace: true })   // 먼저 화면을 옮기고 로그아웃 (내 정보 화면이 로그인 화면으로 잠깐 바뀌지 않게)
      await signOut()
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="auth-box wide">
      <h1>내 정보</h1>
      {welcome && <p className="welcome">가입을 환영해요! 바로 로그인됐어요.</p>}
      <table className="info">
        <tbody>
          <tr><th>이름</th><td>{me.nameMasked}</td></tr>
          <tr><th>아이디</th><td>{me.loginId ?? '(소셜 로그인)'}</td></tr>
          <tr><th>이메일</th><td>{me.emailMasked}</td></tr>
          <tr><th>휴대폰</th><td>{me.phoneMasked}</td></tr>
          <tr><th>가입일</th><td>{me.joinedAt.slice(0, 10)}</td></tr>
          <tr><th>마케팅 수신</th><td>{me.marketingAgreed ? '동의' : '동의 안 함'}</td></tr>
          {me.status === 'WITHDRAW_REQUESTED' && <tr><th>상태</th><td>탈퇴 신청 중 (유예 기간)</td></tr>}
        </tbody>
      </table>
      <p className="field-info">개인정보는 일부를 가려서 보여 줘요.</p>
      <button type="button" className="btn-sub" onClick={out} disabled={busy}>로그아웃</button>
    </div>
  )
}
