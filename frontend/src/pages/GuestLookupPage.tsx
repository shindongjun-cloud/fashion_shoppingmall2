import { useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { ApiError } from '../api/auth'
import { guestLookup } from '../api/order'

// 비회원 주문 조회: 주문번호 + 조회 비밀번호 → 30분 조회 세션 → 주문 상세(취소·반품·구매 확정은 회원과 같은 화면)
export default function GuestLookupPage() {
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const [orderNo, setOrderNo] = useState(params.get('orderNo') ?? '')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const submit = async (e: React.FormEvent) => {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const r = await guestLookup(orderNo.trim(), password)
      navigate(`/orders/${encodeURIComponent(r.orderNo)}`)
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '조회하지 못했어요. 잠시 뒤에 다시 해 주세요')
      setPassword('')
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="auth-box" onSubmit={submit} noValidate>
      <h1>비회원 주문 조회</h1>
      <label className="field">
        <span>주문번호</span>
        <input value={orderNo} onChange={(e) => setOrderNo(e.target.value)} placeholder="20261206-12345678" inputMode="numeric" autoComplete="off" />
      </label>
      <label className="field">
        <span>주문 조회 비밀번호</span>
        <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" />
      </label>
      <p className="field-info">주문할 때 정한 비밀번호예요. 5번 틀리면 30분 동안 잠겨요. 조회는 30분 동안 유지돼요.</p>
      {error && <div className="form-error"><p>{error}</p></div>}
      <button type="submit" className="btn-main" disabled={busy || !orderNo.trim() || !password}>{busy ? '확인 중…' : '주문 조회'}</button>
      <p className="auth-alt">회원이면 <Link to="/login?next=/orders">로그인</Link>해서 주문 내역을 보세요.</p>
    </form>
  )
}
