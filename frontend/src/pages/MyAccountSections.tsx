import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import PhoneVerify from '../components/PhoneVerify'
import DeliveryRequestSelect from '../components/DeliveryRequestSelect'
import { formatPhone } from '../components/phone'
import { fetchDemoStatus } from '../api/agentDemo'
import { useAuth } from '../auth/AuthContext'
import { ApiError } from '../api/auth'
import type { NewAddress } from '../api/order'
import {
  AGENT_LEVEL_LABEL, GRANT_STATUS_LABEL, changeEmail, changePassword, changePhone, deleteAddress, fetchAddresses, fetchMyAgents,
  revokeAgent, sendEmailChangeCode, setDefaultAddress, setMarketing, updateAddress, type Address, type MyGrant,
} from '../api/account'

type Msg = { ok: boolean; text: string } | null
const errText = (e: unknown) => (e instanceof ApiError ? e.problems.join(' / ') : '처리하지 못했어요')

function useRunner() {
  const [busy, setBusy] = useState(false)
  const [msg, setMsg] = useState<Msg>(null)
  const run = (p: () => Promise<string>) => {
    setBusy(true); setMsg(null)
    p().then((t) => setMsg({ ok: true, text: t }), (e) => setMsg({ ok: false, text: errText(e) })).finally(() => setBusy(false))
  }
  return { busy, msg, run }
}

// 계정 정보 바꾸기: 비밀번호 · 휴대폰 · 이메일(코드 확인) · 마케팅 수신
export function AccountBox() {
  const { me, setMe } = useAuth()
  const [open, setOpen] = useState<'pw' | 'phone' | 'email' | null>(null)
  const { busy, msg, run } = useRunner()
  const [cur, setCur] = useState(''); const [next, setNext] = useState(''); const [next2, setNext2] = useState('')
  const [phone, setPhone] = useState('')
  const [phoneVid, setPhoneVid] = useState<number | null>(null)
  const [email, setEmail] = useState(''); const [vid, setVid] = useState<number | null>(null); const [code, setCode] = useState(''); const [demo, setDemo] = useState<string | null>(null)
  if (!me) return null
  const toggle = (k: typeof open) => { setOpen((o) => (o === k ? null : k)); setVid(null); setDemo(null); setCode('') }
  return (
    <section className="my-account">
      <h2>계정 관리</h2>
      {msg && <p className={msg.ok ? 'welcome' : 'form-error'}>{msg.text}</p>}
      <div className="row-buttons">
        {me.loginId && <button type="button" className="btn-sub" onClick={() => toggle('pw')}>비밀번호 변경</button>}
        <button type="button" className="btn-sub" onClick={() => toggle('phone')}>휴대폰 변경</button>
        <button type="button" className="btn-sub" onClick={() => toggle('email')}>이메일 변경</button>
        <button type="button" className="btn-sub" disabled={busy} onClick={() => run(async () => {
          const r = await setMarketing(!me.marketingAgreed); setMe(r); return r.marketingAgreed ? '마케팅 수신에 동의했어요' : '마케팅 수신 동의를 철회했어요'
        })}>마케팅 수신 {me.marketingAgreed ? '철회' : '동의'}</button>
      </div>
      {open === 'pw' && (
        <div className="claim-panel">
          <label className="claim-field">지금 비밀번호<input type="password" value={cur} autoComplete="current-password" onChange={(e) => setCur(e.target.value)} /></label>
          <label className="claim-field">새 비밀번호 (영문·숫자 포함 8~20자)<input type="password" value={next} autoComplete="new-password" onChange={(e) => setNext(e.target.value)} /></label>
          <label className="claim-field">새 비밀번호 확인<input type="password" value={next2} autoComplete="new-password" onChange={(e) => setNext2(e.target.value)} /></label>
          {next2 && next !== next2 && <p className="form-error">새 비밀번호가 서로 달라요</p>}
          <button type="button" className="btn-main" disabled={busy || !cur || !next || next !== next2} onClick={() => run(async () => {
            await changePassword(cur, next); setCur(''); setNext(''); setNext2(''); setOpen(null); return '비밀번호를 바꿨어요. 다른 기기는 로그아웃됐어요'
          })}>바꾸기</button>
        </div>
      )}
      {open === 'phone' && (
        <div className="claim-panel">
          <PhoneVerify phone={phone} onPhone={setPhone} verifiedId={phoneVid} onVerified={setPhoneVid} change />
          <p className="hint small">새 번호로 받은 인증번호를 확인해야 바꿀 수 있어요. 데모라 실제 문자 대신 화면과 데모 메일함에 보여 줘요.</p>
          <button type="button" className="btn-main" disabled={busy || phoneVid == null} onClick={() => run(async () => {
            setMe(await changePhone(phone.trim(), phoneVid!)); setPhone(''); setPhoneVid(null); setOpen(null); return '휴대폰 번호를 바꿨어요'
          })}>바꾸기</button>
        </div>
      )}
      {open === 'email' && (
        <div className="claim-panel">
          <label className="claim-field">새 이메일<input type="email" value={email} disabled={vid !== null} onChange={(e) => setEmail(e.target.value)} /></label>
          {vid === null ? (
            <button type="button" className="btn-main" disabled={busy || !email.trim()} onClick={() => run(async () => {
              const r = await sendEmailChangeCode(email.trim()); setVid(r.verificationId); setDemo(r.demoCode ?? null); return '새 이메일로 확인 코드를 보냈어요 (10분 안에 입력)'
            })}>코드 받기</button>
          ) : (<>
            {demo && <p className="hint">데모 모드: 메일 대신 화면에 보여 줘요 → <b>{demo}</b></p>}
            <label className="claim-field">확인 코드 6자리<input value={code} inputMode="numeric" maxLength={6} onChange={(e) => setCode(e.target.value)} /></label>
            <button type="button" className="btn-main" disabled={busy || code.length !== 6} onClick={() => run(async () => {
              setMe(await changeEmail(email.trim(), vid, code)); setOpen(null); setEmail(''); setVid(null); return '이메일을 바꿨어요'
            })}>확인</button>
          </>)}
        </div>
      )}
    </section>
  )
}

const EMPTY: NewAddress = { alias: '', recipientName: '', recipientPhone: '', zipCode: '', roadAddress: '', detailAddress: '', deliveryRequest: '', isDefault: false }

// 배송지 관리: 목록 · 고치기 · 지우기 · 기본 배송지 (새 배송지는 주문서에서 추가)
export function AddressBox() {
  const [list, setList] = useState<Address[] | null>(null)
  const [edit, setEdit] = useState<{ seq: number; f: NewAddress } | null>(null)
  const { busy, msg, run } = useRunner()
  useEffect(() => { fetchAddresses().then(setList, () => setList([])) }, [])
  if (!list) return null
  const set = (k: keyof NewAddress, v: string) => setEdit((e) => (e ? { ...e, f: { ...e.f, [k]: v } } : e))
  const fields: [keyof NewAddress, string][] = [['alias', '이름(집·회사)'], ['recipientName', '받는 분'], ['recipientPhone', '연락처'], ['zipCode', '우편번호'],
    ['roadAddress', '도로명 주소'], ['detailAddress', '상세 주소']]
  return (
    <section className="my-address">
      <h2>배송지 관리</h2>
      {msg && <p className={msg.ok ? 'welcome' : 'form-error'}>{msg.text}</p>}
      {list.length === 0 ? <p className="hint">저장한 배송지가 없어요. 주문서에서 추가할 수 있어요.</p> : (
        <ul className="address-list">
          {list.map((a) => (
            <li key={a.addressSeq}>
              <div><strong>{a.alias}</strong>{a.isDefault && <span className="tag">기본</span>}</div>
              <div>{a.recipientName} · {a.recipientPhone}</div>
              <div>[{a.zipCode}] {a.roadAddress} {a.detailAddress}</div>
              {a.deliveryRequest && <div className="hint small">{a.deliveryRequest}</div>}
              <div className="row-buttons">
                <button type="button" className="btn-link" onClick={() => setEdit({ seq: a.addressSeq, f: { ...EMPTY, ...a, detailAddress: a.detailAddress ?? '', deliveryRequest: a.deliveryRequest ?? '' } })}>고치기</button>
                {!a.isDefault && <button type="button" className="btn-link" disabled={busy} onClick={() => run(async () => { setList(await setDefaultAddress(a.addressSeq)); return '기본 배송지로 정했어요' })}>기본으로</button>}
                <button type="button" className="btn-link" disabled={busy} onClick={() => {
                  if (confirm('이 배송지를 지울까요?')) run(async () => { setList(await deleteAddress(a.addressSeq)); return '배송지를 지웠어요' })
                }}>지우기</button>
              </div>
            </li>
          ))}
        </ul>
      )}
      {edit && (
        <div className="claim-panel">
          {fields.map(([k, label]) => (
            <label key={k} className="claim-field">{label}
              <input value={String(edit.f[k] ?? '')} {...(k === 'recipientPhone' ? { inputMode: 'tel' as const, maxLength: 13 } : {})}
                     onChange={(e) => set(k, k === 'recipientPhone' ? formatPhone(e.target.value) : e.target.value)} /></label>
          ))}
          <div className="claim-field">배송 요청
            <DeliveryRequestSelect key={edit.seq} value={edit.f.deliveryRequest} onChange={(v) => set('deliveryRequest', v)} />
          </div>
          <div className="row-buttons">
            <button type="button" className="btn-main" disabled={busy} onClick={() => run(async () => { setList(await updateAddress(edit.seq, edit.f)); setEdit(null); return '배송지를 고쳤어요' })}>저장</button>
            <button type="button" className="btn-sub" onClick={() => setEdit(null)}>닫기</button>
          </div>
        </div>
      )}
    </section>
  )
}

// 연결한 AI 에이전트: 맡긴 단계·기간, 철회
export function AgentGrantsBox() {
  const [list, setList] = useState<MyGrant[] | null>(null)
  const [demo, setDemo] = useState(false)
  const { busy, msg, run } = useRunner()
  useEffect(() => { fetchMyAgents().then(setList, () => setList([])) }, [])
  useEffect(() => { fetchDemoStatus().then(() => setDemo(true), () => setDemo(false)) }, [])   // 데모 모드에서만 체험 링크
  if (!list) return null
  return (
    <section className="my-agents">
      <h2>연결한 AI 에이전트</h2>
      {demo && (   // 데모 모드에서만. 제목은 마이 페이지에서 숨겨지므로 제목 밖에 둬요
        <p className="agent-demo-entry">
          버튼으로 에이전트 연결 → 상품 검색 → 장바구니 담기 → 철회까지 직접 해 볼 수 있어요.{' '}
          <Link to="/agent/demo" className="btn-sub">AI 에이전트 체험하기 →</Link>
        </p>
      )}
      {msg &&<p className={msg.ok ? 'welcome' : 'form-error'}>{msg.text}</p>}
      {list.length === 0 ? <p className="hint">연결한 에이전트가 없어요. 에이전트 서비스에서 "쇼핑몰 연결"을 누르면 여기서 동의해요.</p> : (
        <table className="info"><tbody>
          {list.map((g) => (
            <tr key={g.grantId}>
              <td><strong>{g.serviceName}</strong><br /><small>{AGENT_LEVEL_LABEL[g.level] ?? g.level} · 하루 {g.dailyLimit}회</small></td>
              <td>{GRANT_STATUS_LABEL[g.status] ?? g.status}<br /><small>{g.createdAt.slice(0, 10)} ~ {g.expiresAt.slice(0, 10)}</small></td>
              <td>{(g.status === 'ACTIVE' || g.status === 'PAUSED') &&
                <button type="button" className="btn-link" disabled={busy} onClick={() => {
                  if (confirm(`${g.serviceName} 연결을 철회할까요? 바로 장바구니에 접근하지 못해요`)) run(async () => { setList(await revokeAgent(g.grantId)); return '연결을 철회했어요' })
                }}>철회</button>}</td>
            </tr>
          ))}
        </tbody></table>
      )}
    </section>
  )
}
