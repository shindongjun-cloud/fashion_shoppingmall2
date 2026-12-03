import { useEffect, useState, type FormEvent } from 'react'
import { useSearchParams } from 'react-router'
import { searchCustomers, viewPrivacy, type CustomerRow, type Page, type PrivacyView } from '../api/admin'
import { ApiError } from '../api/auth'
import { useAdmin } from './useAdmin'

const REASONS = [
  { value: 'INQUIRY', label: '고객 문의' },
  { value: 'DELIVERY_ISSUE', label: '배송 문제' },
  { value: 'REFUND', label: '환불' },
  { value: 'ETC', label: '기타 (상세 사유 필수)' },
]

const dateText = (s: string) => s.slice(0, 10)

// 로그인 수단 코드 → 화면 글자 (OWN, KAKAO → 아이디, 카카오)
const LOGIN_NAMES: Record<string, string> = { OWN: '아이디', KAKAO: '카카오', NAVER: '네이버', GOOGLE: '구글', APPLE: '애플' }
const loginText = (s: string | null) => (s ? s.split(', ').map((x) => LOGIN_NAMES[x] ?? x).join(', ') : '-')

// 고객 목록: 가린 값만 보여요(AD-75, 내보내기 없음). 전체 값은 줄마다 "열람" → 사유 + (10분 지났으면) OTP
export default function AdminCustomersPage() {
  const { me } = useAdmin()
  const [params, setParams] = useSearchParams()
  const q = params.get('q') ?? ''
  const page = Number(params.get('page') ?? '1') || 1
  const [input, setInput] = useState(q)
  const [data, setData] = useState<Page<CustomerRow> | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [opened, setOpened] = useState<number | null>(null)   // 열람 창을 연 회원번호

  useEffect(() => {
    let alive = true
    searchCustomers(q, page).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.message : '목록을 불러오지 못했어요') } },
    )
    return () => { alive = false }
  }, [q, page])

  const search = (e: FormEvent) => {
    e.preventDefault()
    setOpened(null)
    setParams(input.trim() ? { q: input.trim() } : {})
  }

  const go = (p: number) => {
    setOpened(null)
    setParams({ ...(q ? { q } : {}), page: String(p) })
  }

  return (
    <section>
      <h1 className="admin-title">고객</h1>
      <form className="admin-search" onSubmit={search}>
        <input value={input} onChange={(e) => setInput(e.target.value)} placeholder="이메일 전체 · 휴대폰 번호 전체 · 회원번호(#12)" />
        <button type="submit" className="btn-sub">찾기</button>
      </form>
      <p className="admin-muted">개인정보는 암호화돼 있어서 일부 글자로는 찾을 수 없어요. 목록에는 가린 값만 보이고, 내려받기는 없어요.</p>
      {error && <div className="form-error"><p>{error}</p></div>}
      {data && (
        <>
          <p className="admin-muted">{data.total.toLocaleString()}명</p>
          <div className="admin-table-wrap">
            <table className="admin-table">
              <thead>
                <tr><th>회원번호</th><th>이름</th><th>이메일</th><th>휴대폰</th><th>로그인</th><th>상태</th><th>가입일</th><th></th></tr>
              </thead>
              <tbody>
                {data.items.map((c) => (
                  <CustomerLine key={c.memberId} c={c} open={opened === c.memberId}
                                canView={!!me?.allowedIp}
                                onToggle={() => setOpened(opened === c.memberId ? null : c.memberId)} />
                ))}
                {data.items.length === 0 && <tr><td colSpan={8} className="admin-empty">찾는 고객이 없어요</td></tr>}
              </tbody>
            </table>
          </div>
          {data.totalPages > 1 && (
            <div className="admin-pager">
              <button type="button" disabled={page <= 1} onClick={() => go(page - 1)}>이전</button>
              <span>{page} / {data.totalPages}</span>
              <button type="button" disabled={page >= data.totalPages} onClick={() => go(page + 1)}>다음</button>
            </div>
          )}
        </>
      )}
    </section>
  )
}

function CustomerLine({ c, open, canView, onToggle }: { c: CustomerRow; open: boolean; canView: boolean; onToggle: () => void }) {
  const kept = c.privacyStatus === 'PRIVACY_STATUS.KEPT'
  return (
    <>
      <tr className={open ? 'open' : undefined}>
        <td data-label="회원번호">#{c.memberId}</td>
        <td data-label="이름">{c.nameMasked ?? '-'}</td>
        <td data-label="이메일">{c.emailMasked ?? '-'}</td>
        <td data-label="휴대폰">{c.phoneMasked ?? '-'}</td>
        <td data-label="로그인">{loginText(c.loginTypes)}</td>
        <td data-label="상태">{c.statusName ?? c.status}</td>
        <td data-label="가입일">{dateText(c.joinedAt)}</td>
        <td>
          <button type="button" className="btn-sub small" disabled={!kept || !canView} onClick={onToggle}
                  title={!kept ? '파기된 개인정보예요' : !canView ? '허용된 IP에서만 열람할 수 있어요' : undefined}>
            {open ? '닫기' : '열람'}
          </button>
        </td>
      </tr>
      {open && (
        <tr className="admin-detail">
          <td colSpan={8}><PrivacyPanel memberId={c.memberId} /></td>
        </tr>
      )}
    </>
  )
}

// 열람: 사유를 고르면 서버가 기록을 남긴 뒤 전체 값을 보내 줘요. 화면을 닫으면 값도 사라져요.
function PrivacyPanel({ memberId }: { memberId: number }) {
  const [reason, setReason] = useState('')
  const [detail, setDetail] = useState('')
  const [otp, setOtp] = useState('')
  const [needOtp, setNeedOtp] = useState(false)
  const [view, setView] = useState<PrivacyView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!reason) { setError('열람 사유를 골라 주세요'); return }
    if (reason === 'ETC' && !detail.trim()) { setError("'기타'는 상세 사유를 적어 주세요"); return }
    if (needOtp && otp.length !== 6) { setError('OTP 6자리를 입력해 주세요'); return }
    setBusy(true)
    try {
      setView(await viewPrivacy(memberId, reason, detail.trim(), otp))
      setError(null)
    } catch (err) {
      const msg = err instanceof ApiError ? err.message : '열람하지 못했어요'
      if (msg.startsWith('OTP_REQUIRED')) {
        setNeedOtp(true)
        setError('마지막 OTP 확인이 10분 넘게 지났어요. OTP를 다시 입력해 주세요')
      } else {
        setError(msg)
      }
      setOtp('')
    } finally {
      setBusy(false)
    }
  }

  if (view) {
    return (
      <div className="privacy-view">
        <table className="info">
          <tbody>
            <tr><th>이름</th><td>{view.name}</td></tr>
            <tr><th>생년월일</th><td>{view.birthDate}</td></tr>
            <tr><th>휴대폰</th><td>{view.phone}</td></tr>
            <tr><th>이메일</th><td>{view.email}</td></tr>
          </tbody>
        </table>
        <p className="admin-muted">열람 기록 #{view.accessId}로 남았어요. 업무 밖으로 옮겨 적거나 내보내지 마세요.</p>
      </div>
    )
  }

  return (
    <form className="privacy-form" onSubmit={submit}>
      <label>
        <span>열람 사유</span>
        <select value={reason} onChange={(e) => setReason(e.target.value)}>
          <option value="">골라 주세요</option>
          {REASONS.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}
        </select>
      </label>
      <label>
        <span>상세 사유 {reason === 'ETC' ? '(필수)' : '(선택)'}</span>
        <input value={detail} onChange={(e) => setDetail(e.target.value)} maxLength={500} placeholder="예: 문의 번호 1234 배송지 확인" />
      </label>
      {needOtp && (
        <label>
          <span>OTP 6자리</span>
          <input value={otp} onChange={(e) => setOtp(e.target.value.replace(/\D/g, '').slice(0, 6))} inputMode="numeric" autoComplete="one-time-code" />
        </label>
      )}
      <button type="submit" className="btn-sub" disabled={busy}>{busy ? '확인 중…' : '개인정보 보기'}</button>
      {error && <p className="field-error">{error}</p>}
      <p className="admin-muted">누가 · 언제 · 누구를 · 왜 봤는지 기록이 남아요.</p>
    </form>
  )
}
