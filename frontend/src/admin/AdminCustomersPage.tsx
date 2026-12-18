import { useEffect, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router'
import { searchCustomers, viewPrivacy, type CustomerRow, type Page, type PrivacyView } from '../api/admin'
import { ApiError } from '../api/auth'
import ReverifyField from './ReverifyField'
import { ListHead, PeriodField, SearchBox, SearchRow } from './searchUi'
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

// 회원 정보 조회 (카페24 "회원 정보 조회" 참고): 검색 표(개인정보 정확히·상태·로그인 수단·가입일) + 목록.
// 가린 값만 보여요(AD-75, 내보내기 없음). 전체 값은 줄마다 "열람" → 사유 + (10분 지났으면) 재인증
// 등급·성별·나이·지역·결혼 등 카페24 조건은 설계에 없는 값이라 넣지 않았어요
export default function AdminCustomersPage() {
  const { me } = useAdmin()
  const [params, setParams] = useSearchParams()
  const get = (k: string) => params.get(k) ?? ''
  const page = Number(params.get('page') ?? '1') || 1
  const [f, setF] = useState({ q: get('q'), status: get('status'), loginType: get('loginType'), joinedFrom: get('joinedFrom'), joinedTo: get('joinedTo') })
  const sort = get('sort')
  const [data, setData] = useState<Page<CustomerRow> | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [opened, setOpened] = useState<number | null>(null)   // 열람 창을 연 회원번호
  const key = params.toString()

  useEffect(() => {
    let alive = true
    const p = new URLSearchParams(key)
    searchCustomers(p.get('q') ?? '', Number(p.get('page') ?? '1') || 1, {
      status: p.get('status') ?? '', loginType: p.get('loginType') ?? '', joinedFrom: p.get('joinedFrom') ?? '', joinedTo: p.get('joinedTo') ?? '', sort: p.get('sort') ?? '',
    }).then(
      (d) => { if (alive) { setData(d); setError(null) } },
      (e) => { if (alive) { setData(null); setError(e instanceof ApiError ? e.message : '목록을 불러오지 못했어요') } },
    )
    return () => { alive = false }
  }, [key])

  const apply = (over: Record<string, string> = {}) => {
    setOpened(null)
    const next: Record<string, string> = {}
    Object.entries({ ...f, sort, ...over }).forEach(([k, v]) => { if (v) next[k] = v.trim() })
    setParams(next)
  }
  const reset = () => { setF({ q: '', status: '', loginType: '', joinedFrom: '', joinedTo: '' }); setOpened(null); setParams({}) }
  const go = (p: number) => { setOpened(null); const n = new URLSearchParams(params); n.set('page', String(p)); setParams(n) }

  return (
    <section>
      <h1 className="admin-title">회원 정보 조회</h1>
      <SearchBox onSearch={() => apply()} onReset={reset}>
        <SearchRow label="개인정보" help="이메일 전체 · 휴대폰 번호 전체 · 회원번호(#12). 암호화돼 있어서 일부 글자로는 못 찾아요">
          <input className="order-keyword" value={f.q} onChange={(e) => setF({ ...f, q: e.target.value })} placeholder="예) user@example.com / 010-1234-5678 / #12" />
        </SearchRow>
        <SearchRow label="회원 상태">
          {[['', '전체'], ['ACTIVE', '정상'], ['SUSPENDED', '이용 정지'], ['WITHDRAW_REQUESTED', '탈퇴 신청'], ['WITHDRAWN', '탈퇴']].map(([v, l]) => (
            <label key={v} className="radio"><input type="radio" name="status" checked={f.status === v} onChange={() => setF({ ...f, status: v })} />{l}</label>
          ))}
        </SearchRow>
        <SearchRow label="로그인 수단">
          {[['', '전체'], ['OWN', '아이디'], ['NAVER', '네이버'], ['KAKAO', '카카오'], ['GOOGLE', '구글']].map(([v, l]) => (
            <label key={v} className="radio"><input type="radio" name="loginType" checked={f.loginType === v} onChange={() => setF({ ...f, loginType: v })} />{l}</label>
          ))}
        </SearchRow>
        <SearchRow label="가입일">
          <PeriodField from={f.joinedFrom} to={f.joinedTo} onChange={(a, b) => setF({ ...f, joinedFrom: a, joinedTo: b })} />
        </SearchRow>
      </SearchBox>
      {error && <div className="form-error"><p>{error}</p></div>}
      <ListHead total={data?.total ?? null} unit="명">
        <select value={sort} onChange={(e) => apply({ sort: e.target.value, page: '' })} aria-label="정렬">
          <option value="">가입일 역순</option>
          <option value="JOINED_ASC">가입일 순</option>
          <option value="PAID_DESC">구매 금액 많은 순</option>
          <option value="ORDERS_DESC">주문 많은 순</option>
        </select>
      </ListHead>
      <div className="admin-table-wrap">
        <table className="admin-table">
          <thead>
            <tr><th>가입일</th><th>회원번호</th><th>이름</th><th>이메일</th><th>휴대폰</th><th>로그인</th><th>상태</th>
              <th className="num">주문</th><th className="num">구매 금액</th><th className="num">적립금</th><th>관련 내역</th></tr>
          </thead>
          <tbody>
            {data?.items.map((c) => (
              <CustomerLine key={c.memberId} c={c} open={opened === c.memberId}
                            canView={!!me?.allowedIp}
                            onToggle={() => setOpened(opened === c.memberId ? null : c.memberId)} />
            ))}
            {data && data.items.length === 0 && <tr><td colSpan={11} className="admin-empty">검색된 회원이 없어요</td></tr>}
          </tbody>
        </table>
      </div>
      {data && data.totalPages > 1 && (
        <div className="admin-pager">
          <button type="button" disabled={page <= 1} onClick={() => go(page - 1)}>이전</button>
          <span>{page} / {data.totalPages}</span>
          <button type="button" disabled={page >= data.totalPages} onClick={() => go(page + 1)}>다음</button>
        </div>
      )}
      <p className="admin-muted">목록에는 가린 값만 보이고 내려받기는 없어요. "열람"은 사유를 남기고 전체 값을 봐요(열람 기록이 남아요).</p>
    </section>
  )
}

function CustomerLine({ c, open, canView, onToggle }: { c: CustomerRow; open: boolean; canView: boolean; onToggle: () => void }) {
  const kept = c.privacyStatus === 'PRIVACY_STATUS.KEPT'
  return (
    <>
      <tr className={open ? 'open' : undefined}>
        <td data-label="가입일">{dateText(c.joinedAt)}</td>
        <td data-label="회원번호">#{c.memberId}</td>
        <td data-label="이름">{c.nameMasked ?? '-'}</td>
        <td data-label="이메일">{c.emailMasked ?? '-'}</td>
        <td data-label="휴대폰">{c.phoneMasked ?? '-'}</td>
        <td data-label="로그인">{loginText(c.loginTypes)}</td>
        <td data-label="상태">{c.statusName ?? c.status}</td>
        <td data-label="주문" className="num">{c.orders}</td>
        <td data-label="구매 금액" className="num">{c.paidTotal.toLocaleString()}원</td>
        <td data-label="적립금" className="num">{c.point.toLocaleString()}P</td>
        <td className="row-links">
          <Link to={`/admin/points?member=${c.memberId}`}>적립금</Link>
          <Link to={`/admin/customers/logins?memberId=${c.memberId}`}>접속</Link>
          <button type="button" className="btn-sub small" disabled={!kept || !canView} onClick={onToggle}
                  title={!kept ? '파기된 개인정보예요' : !canView ? '허용된 IP에서만 열람할 수 있어요' : undefined}>
            {open ? '닫기' : '열람'}
          </button>
        </td>
      </tr>
      {open && (
        <tr className="admin-detail">
          <td colSpan={11}><PrivacyPanel memberId={c.memberId} /></td>
        </tr>
      )}
    </>
  )
}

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
    if (needOtp && otp.length !== 6) { setError('6자리를 입력해 주세요'); return }
    setBusy(true)
    try {
      setView(await viewPrivacy(memberId, reason, detail.trim(), otp))
      setError(null)
    } catch (err) {
      const msg = err instanceof ApiError ? err.message : '열람하지 못했어요'
      if (msg.startsWith('OTP_REQUIRED')) {
        setNeedOtp(true)
        setError('마지막 확인이 10분 넘게 지났어요. 다시 확인해 주세요')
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
      {needOtp && <ReverifyField value={otp} onChange={setOtp} />}
      <button type="submit" className="btn-sub" disabled={busy}>{busy ? '확인 중…' : '개인정보 보기'}</button>
      {error && <p className="field-error">{error}</p>}
      <p className="admin-muted">누가 · 언제 · 누구를 · 왜 봤는지 기록이 남아요.</p>
    </form>
  )
}
