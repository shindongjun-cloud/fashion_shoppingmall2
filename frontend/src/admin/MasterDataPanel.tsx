import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { ApiError } from '../api/auth'
import {
  activateBusinessInfo, activateFeePolicy, addZone, confirmCalendarYear, deleteBusinessInfo, deleteFeePolicy, deleteTerms, deleteZone,
  fetchBusinessInfos, fetchCalendar, fetchCodeGroups, fetchCodes, fetchFeePolicies, fetchTerms, fetchTermsDoc, finalizeTerms,
  prepareCalendarYear, saveBusinessInfo, saveCode, saveFeePolicy, saveTerms, setCalendarDay, setCodeStatus,
  type BusinessInfo, type CalendarMonth, type Code, type CodeGroup, type FeeForm, type FeePolicy, type TermsForm, type TermsRow,
} from '../api/master'
import { won } from './orderQuery'

// 기준 정보 (최고 관리자, 관리자 계정 화면의 탭): 영업일 달력 · 공통 코드 · 약관 · 사업자 정보 · 배송비와 배송 구역
// 바꿀 때마다 사유를 받아 감사 로그에 남겨요. 확정·사용한 버전은 고치지 않고 새 버전을 만들어요(주문·동의가 그 버전을 가리켜요)
type Tab = 'CALENDAR' | 'CODES' | 'TERMS' | 'BUSINESS' | 'FEES'
const TABS: [Tab, string][] = [['CALENDAR', '영업일 달력'], ['CODES', '공통 코드'], ['TERMS', '약관'], ['BUSINESS', '사업자 정보'], ['FEES', '배송비 · 배송 구역']]
const errText = (e: unknown) => (e instanceof ApiError ? e.message : '처리하지 못했어요')
const dt = (s: string) => s.replace('T', ' ').slice(0, 16)
const toInput = (s: string) => s.slice(0, 16)
const fromInput = (s: string) => (s.length === 16 ? `${s}:00` : s)
const isFuture = (s: string) => new Date(s).getTime() > Date.now()
const within7Days = (s: string) => new Date(s).getTime() - Date.now() < 7 * 86400000
const thisMonth = () => { const n = new Date(); return { y: n.getFullYear(), m: n.getMonth() + 1 } }
const tomorrow = () => { const d = new Date(Date.now() + 86400000); d.setHours(0, 0, 0, 0); return `${d.toLocaleDateString('sv-SE')}T00:00` }

/** 결과 문구·오류 + 사유 칸 (탭마다 하나) */
function useWork() {
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const run = async (fn: () => Promise<{ message: string }>, after?: () => void) => {
    setBusy(true); setNotice(null); setError(null)
    try { const r = await fn(); setNotice(r.message); after?.() } catch (e) { setError(errText(e)) } finally { setBusy(false) }
  }
  const box: ReactNode = <>
    {notice && <p className="welcome">{notice}</p>}
    {error && <div className="form-error"><p>{error}</p></div>}
  </>
  const reasonField: ReactNode = (
    <label className="master-reason">변경 사유 (감사 로그에 남아요)
      <input value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} placeholder="예: 2027년 설 연휴 정부 발표 반영" />
    </label>
  )
  return { run, busy, reason, box, reasonField, setError }
}

export default function MasterDataPanel() {
  const [tab, setTab] = useState<Tab>('CALENDAR')
  return (
    <div className="master">
      <p className="admin-muted">쇼핑몰이 기준으로 쓰는 값이에요. 바꿀 때마다 사유를 적고, 감사 로그에 남아요. 약관·사업자 정보·배송비는 지금 버전을 고치지 않고
        <b> 새 버전을 만들어 시작 일시</b>를 정해요(지난 주문·동의는 그때 버전을 그대로 가리켜요).</p>
      <div className="order-tabs sub">
        {TABS.map(([k, label]) => <button key={k} type="button" className={tab === k ? 'on' : ''} onClick={() => setTab(k)}>{label}</button>)}
      </div>
      {tab === 'CALENDAR' && <CalendarTab />}
      {tab === 'CODES' && <CodesTab />}
      {tab === 'TERMS' && <TermsTab />}
      {tab === 'BUSINESS' && <BusinessTab />}
      {tab === 'FEES' && <FeesTab />}
    </div>
  )
}

// ================================================================ 영업일 달력

const HOLIDAY: Record<string, string> = {
  NONE: '평일', WEEKEND: '주말', PUBLIC: '공휴일', SUBSTITUTE: '대체공휴일', TEMPORARY: '임시공휴일', COMPANY: '회사 휴무', COURIER: '택배 휴무',
}

function CalendarTab() {
  const [ym, setYm] = useState(thisMonth)
  const [data, setData] = useState<CalendarMonth | null>(null)
  const [pick, setPick] = useState<string | null>(null)
  const [type, setType] = useState('PUBLIC')
  const [name, setName] = useState('')
  const [confirmed, setConfirmed] = useState(true)
  const w = useWork()
  const { setError } = w
  const load = useCallback(() => { fetchCalendar(ym.y, ym.m).then(setData, (e) => setError(errText(e))) }, [ym, setError])
  useEffect(load, [load])
  const move = (d: number) => setYm(({ y, m }) => { const t = m + d; return t < 1 ? { y: y - 1, m: 12 } : t > 12 ? { y: y + 1, m: 1 } : { y, m: t } })
  const first = data?.days[0] ? new Date(`${data.days[0].date}T00:00:00`).getDay() : 0
  const picked = data?.days.find((d) => d.date === pick)
  return (
    <section className="master-section">
      <p className="admin-muted">환불 기한(3영업일)·출고 기한을 이 달력으로 세요. 설·추석·대체·임시공휴일은 정부 발표 뒤 직접 넣고, 회사·택배 휴무는 법정 영업일이라
        기한 계산에는 영향이 없고 출고·집하만 멈춰요. 이미 정해진 기한은 바꾸지 않아요.</p>
      {w.box}
      <div className="master-cal-head">
        <button type="button" className="btn-sub small" onClick={() => move(-1)}>◀</button>
        <b>{ym.y}년 {ym.m}월</b>
        <button type="button" className="btn-sub small" onClick={() => move(1)}>▶</button>
        {data && <small className="admin-muted">{ym.y}년 {data.yearReady ? `예정 ${data.plannedInYear}일 남음` : '달력 없음'}</small>}
      </div>
      {data && !data.yearReady && (
        <p><button type="button" className="btn-sub small" disabled={w.busy} onClick={() => w.run(() => prepareCalendarYear(ym.y), load)}>{ym.y}년 달력 만들기</button></p>
      )}
      {data && data.days.length > 0 && (
        <div className="master-cal">
          {['일', '월', '화', '수', '목', '금', '토'].map((d) => <div key={d} className="master-cal-dow">{d}</div>)}
          {Array.from({ length: first }).map((_, i) => <div key={`e${i}`} />)}
          {data.days.map((d) => (
            <button key={d.date} type="button" onClick={() => { setPick(d.date); setType(d.holidayType === 'NONE' || d.holidayType === 'WEEKEND' ? 'PUBLIC' : d.holidayType); setName(d.holidayName ?? '') }}
              className={`master-day${d.legalBusinessDay ? '' : ' off'}${!d.shippingDay && d.legalBusinessDay ? ' noship' : ''}${pick === d.date ? ' on' : ''}`}>
              <span>{Number(d.date.slice(8))}</span>
              <small>{d.holidayType === 'NONE' ? (d.legalBusinessDay ? `#${d.seq}` : '') : d.holidayName ?? HOLIDAY[d.holidayType]}</small>
              {d.status === 'CONFIRMED' && <i>확정</i>}
            </button>
          ))}
        </div>
      )}
      {picked && (
        <div className="master-form">
          <h3>{picked.date} ({HOLIDAY[picked.holidayType]}{picked.holidayName ? ` · ${picked.holidayName}` : ''})</h3>
          {picked.changeReason && <p className="admin-muted">지난 사유: {picked.changeReason}</p>}
          {picked.holidayType === 'WEEKEND' ? <p className="admin-muted">주말은 바꿀 수 없어요.</p> : <>
            <label>휴일 구분
              <select value={type} onChange={(e) => setType(e.target.value)}>
                {['NONE', 'PUBLIC', 'SUBSTITUTE', 'TEMPORARY', 'COMPANY', 'COURIER'].map((t) => <option key={t} value={t}>{t === 'NONE' ? '평일로 되돌리기' : HOLIDAY[t]}</option>)}
              </select>
            </label>
            {type !== 'NONE' && <label>휴일 이름<input value={name} maxLength={50} onChange={(e) => setName(e.target.value)} placeholder="예: 설날" /></label>}
            <label className="check"><input type="checkbox" checked={confirmed} onChange={(e) => setConfirmed(e.target.checked)} /> 정부 발표로 확정된 날</label>
            {w.reasonField}
            <button type="button" className="btn-main small" disabled={w.busy || !w.reason.trim()}
              onClick={() => w.run(() => setCalendarDay(picked.date, { type, name, reason: w.reason, confirmed }), load)}>저장</button>
          </>}
        </div>
      )}
      {data?.yearReady && data.plannedInYear > 0 && (
        <div className="master-form">
          <h3>{ym.y}년 전체 확정</h3>
          <p className="admin-muted">설·추석·대체공휴일을 다 넣은 뒤 눌러요. 남은 "예정" {data.plannedInYear}일이 "확정"이 돼요.</p>
          {!picked && w.reasonField}
          <button type="button" className="btn-sub small" disabled={w.busy || !w.reason.trim()}
            onClick={() => { if (window.confirm(`${ym.y}년 달력을 확정할까요?`)) w.run(() => confirmCalendarYear(ym.y, w.reason), load) }}>{ym.y}년 확정</button>
        </div>
      )}
    </section>
  )
}

// ================================================================ 공통 코드

const EMPTY_CODE = { value: '', adminName: '', customerName: '', description: '', order: 0, settingValue: '' }

function CodesTab() {
  const [groups, setGroups] = useState<CodeGroup[] | null>(null)
  const [group, setGroup] = useState<string>('BANK')
  const [codes, setCodes] = useState<Code[] | null>(null)
  const [form, setForm] = useState<typeof EMPTY_CODE | null>(null)
  const w = useWork()
  const { setError } = w
  useEffect(() => { fetchCodeGroups().then(setGroups, (e) => setError(errText(e))) }, [setError])
  const load = useCallback(() => { fetchCodes(group).then(setCodes, (e) => setError(errText(e))) }, [group, setError])
  useEffect(load, [load])
  const g = groups?.find((x) => x.id === group)
  const editable = g?.manage === 'OPERATION'
  return (
    <section className="master-section">
      <p className="admin-muted"><b>운영 코드</b>(은행·카드사·택배사·탈퇴 사유·치수 항목·안전 재고·관리자 허용 IP)만 화면에서 추가·수정·중지해요.
        <b> 시스템 코드</b>는 트리거·프로그램이 읽어서 보기만 해요(X-13). 코드값은 데이터가 가리켜서 만든 뒤 바꾸지 않고, 안 쓰면 "중지"해요.</p>
      {w.box}
      <label className="master-group">코드 그룹
        <select value={group} onChange={(e) => { setGroup(e.target.value); setForm(null) }}>
          {groups && <>
            <optgroup label="운영 코드 (수정 가능)">{groups.filter((x) => x.manage === 'OPERATION').map((x) => <option key={x.id} value={x.id}>{x.name} ({x.codes})</option>)}</optgroup>
            <optgroup label="시스템 코드 (보기만)">{groups.filter((x) => x.manage !== 'OPERATION').map((x) => <option key={x.id} value={x.id}>{x.name} ({x.codes})</option>)}</optgroup>
          </>}
        </select>
      </label>
      {g?.description && <p className="admin-muted">{g.description}</p>}
      {editable && !form && <p><button type="button" className="btn-sub small" onClick={() => setForm({ ...EMPTY_CODE, order: ((codes?.length ?? 0) + 1) * 10 })}>코드 추가</button></p>}
      {form && (
        <div className="master-form">
          <h3>{codes?.some((c) => c.value === form.value) ? `${form.value} 고치기` : '새 코드'}</h3>
          <label>코드값 (영어 대문자)<input value={form.value} maxLength={30} disabled={codes?.some((c) => c.value === form.value)}
            onChange={(e) => setForm({ ...form, value: e.target.value.toUpperCase() })} placeholder="예: TOSS_BANK" /></label>
          <label>관리자용 이름<input value={form.adminName} maxLength={50} onChange={(e) => setForm({ ...form, adminName: e.target.value })} /></label>
          <label>고객 표시 이름 (없으면 비워요)<input value={form.customerName} maxLength={50} onChange={(e) => setForm({ ...form, customerName: e.target.value })} /></label>
          <label>설명<input value={form.description} maxLength={1000} onChange={(e) => setForm({ ...form, description: e.target.value })} /></label>
          <label>표시 순서<input type="number" value={form.order} onChange={(e) => setForm({ ...form, order: Number(e.target.value) })} /></label>
          {g && g.settingType !== 'NONE' && (
            <label>설정 값 ({g.settingType === 'INTEGER' ? '정수' : g.id === 'ADMIN_ALLOWED_IP' ? 'CIDR, 예: 203.0.113.0/24' : '글'})
              <input value={form.settingValue} maxLength={200} onChange={(e) => setForm({ ...form, settingValue: e.target.value })} /></label>
          )}
          {w.reasonField}
          <div className="master-actions">
            <button type="button" className="btn-main small" disabled={w.busy || !w.reason.trim()}
              onClick={() => w.run(() => saveCode(group, { ...form, reason: w.reason }), () => { setForm(null); load() })}>저장</button>
            <button type="button" className="btn-link" onClick={() => setForm(null)}>닫기</button>
          </div>
        </div>
      )}
      {!form && editable && w.reasonField}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>코드값</th><th>관리자용 이름</th><th>고객 표시</th><th>순서</th>{g && g.settingType !== 'NONE' && <th>설정 값</th>}<th>상태</th>{editable && <th></th>}</tr></thead>
          <tbody>
            {codes?.map((c) => (
              <tr key={c.codeId} className={c.status === 'ACTIVE' ? '' : 'row-muted'}>
                <td className="mono" data-label="코드값">{c.value}</td>
                <td data-label="관리자용 이름">{c.adminName}{c.description && <><br /><small className="admin-muted">{c.description}</small></>}</td>
                <td data-label="고객 표시">{c.customerName ?? '-'}</td>
                <td data-label="순서">{c.order}</td>
                {g && g.settingType !== 'NONE' && <td className="mono" data-label="설정 값">{c.settingValue ?? '-'}</td>}
                <td data-label="상태">{c.status === 'ACTIVE' ? '사용' : '중지'}</td>
                {editable && <td data-label="처리">
                  <button type="button" className="btn-link" onClick={() => setForm({
                    value: c.value, adminName: c.adminName, customerName: c.customerName ?? '', description: c.description ?? '', order: c.order, settingValue: c.settingValue ?? '',
                  })}>고치기</button>
                  <button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()} title={w.reason.trim() ? '' : '변경 사유를 먼저 적어요'}
                    onClick={() => w.run(() => setCodeStatus(group, c.value, c.status !== 'ACTIVE', w.reason), load)}>{c.status === 'ACTIVE' ? '중지' : '다시 사용'}</button>
                </td>}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

// ================================================================ 약관

const TERMS_TYPES: [string, string][] = [['SERVICE', '이용약관'], ['PRIVACY', '개인정보 수집·이용'], ['GUEST_PRIVACY', '비회원 개인정보'], ['MARKETING', '마케팅 수신'],
  ['PURCHASE', '구매 조건'], ['AGENT', '에이전트 이용 약관'], ['ADMIN_PLEDGE', '관리자 보안 서약']]

function TermsTab() {
  const [rows, setRows] = useState<TermsRow[] | null>(null)
  const [edit, setEdit] = useState<{ id: number | null; f: TermsForm } | null>(null)
  const [view, setView] = useState<{ title: string; content: string } | null>(null)
  const w = useWork()
  const { setError } = w
  const load = useCallback(() => { fetchTerms().then(setRows, (e) => setError(errText(e))) }, [setError])
  useEffect(load, [load])
  const open = async (r: TermsRow, copy: boolean) => {
    try {
      const d = await fetchTermsDoc(r.id)
      if (!copy && r.status === 'FINAL') { setView({ title: `${d.title} ${d.version}`, content: d.content }); return }
      const [a, b] = d.version.split('.').map(Number)
      setEdit(copy
        ? { id: null, f: { type: d.type, version: `${a}.${b + 1}`, title: d.title, content: d.content, required: d.required, startAt: tomorrow(), reason: '' } }
        : { id: d.id, f: { version: d.version, title: d.title, content: d.content, required: d.required, startAt: toInput(d.startAt), reason: '' } })
      setView(null)
    } catch (e) { setError(errText(e)) }
  }
  const soon = edit && within7Days(edit.f.startAt)
  return (
    <section className="master-section">
      <p className="admin-muted">확정한 약관은 고치지 않아요(C-60). 고칠 땐 지금 버전에서 <b>"새 버전"</b>을 만들어 시행 시작을 정하고 확정해요. 고객 화면·새 동의는 시행 시작이 지난 확정 버전 중
        가장 최근 것을 써요. 시행 전에 고객에게 알리는 기간(보통 7일, 불리한 변경 30일)은 <b>검증 필요</b>예요.</p>
      {w.box}
      {edit && (
        <div className="master-form wide">
          <h3>{edit.id == null ? '새 버전 작성' : '작성 중 버전 고치기'}</h3>
          {edit.id == null && (
            <label>약관 구분<select value={edit.f.type} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, type: e.target.value } })}>
              {TERMS_TYPES.map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select></label>
          )}
          <label>버전<input value={edit.f.version} maxLength={10} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, version: e.target.value } })} /></label>
          <label>제목<input value={edit.f.title} maxLength={200} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, title: e.target.value } })} /></label>
          <label>시행 시작<input type="datetime-local" value={edit.f.startAt} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, startAt: e.target.value } })} /></label>
          {soon && <p className="work-note">시행까지 7일이 안 남았어요. 고객 공지 기간을 확인해 주세요(검증 필요).</p>}
          <label className="check"><input type="checkbox" checked={edit.f.required} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, required: e.target.checked } })} /> 필수 동의</label>
          <label>본문<textarea rows={14} value={edit.f.content} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, content: e.target.value } })} /></label>
          {w.reasonField}
          <div className="master-actions">
            <button type="button" className="btn-main small" disabled={w.busy || !w.reason.trim()}
              onClick={() => w.run(() => saveTerms(edit.id, { ...edit.f, startAt: fromInput(edit.f.startAt), reason: w.reason }), () => { setEdit(null); load() })}>작성 중으로 저장</button>
            <button type="button" className="btn-link" onClick={() => setEdit(null)}>닫기</button>
          </div>
        </div>
      )}
      {view && (
        <div className="master-form wide">
          <h3>{view.title}</h3>
          <pre className="master-terms">{view.content}</pre>
          <button type="button" className="btn-link" onClick={() => setView(null)}>닫기</button>
        </div>
      )}
      {!edit && w.reasonField}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>구분</th><th>버전</th><th>제목</th><th>시행 시작</th><th>상태</th><th>처리</th></tr></thead>
          <tbody>
            {rows?.map((r) => (
              <tr key={r.id}>
                <td data-label="구분">{r.typeName}</td>
                <td className="mono" data-label="버전">{r.version}</td>
                <td data-label="제목">{r.title}{r.required && <small className="admin-muted"> (필수)</small>}<br /><small className="admin-muted">{r.length.toLocaleString()}자</small></td>
                <td data-label="시행 시작">{dt(r.startAt)}</td>
                <td data-label="상태"><span className="issue-badge">{r.status === 'DRAFT' ? '작성 중' : r.current ? '지금 사용' : isFuture(r.startAt) ? '시행 예정' : '지난 버전'}</span></td>
                <td data-label="처리">
                  <button type="button" className="btn-link" onClick={() => open(r, false)}>{r.status === 'DRAFT' ? '고치기' : '보기'}</button>
                  {r.status === 'FINAL' && r.current && <button type="button" className="btn-link" onClick={() => open(r, true)}>새 버전</button>}
                  {r.status === 'DRAFT' && <>
                    <button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()}
                      onClick={() => { if (window.confirm(`${r.title} ${r.version}을(를) 확정할까요? 확정하면 고칠 수 없어요`)) w.run(() => finalizeTerms(r.id, w.reason), load) }}>확정</button>
                    <button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()} onClick={() => w.run(() => deleteTerms(r.id, w.reason), load)}>지우기</button>
                  </>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

// ================================================================ 사업자 정보

const BIZ_FIELDS: [keyof BusinessInfo, string, boolean][] = [
  ['companyName', '상호', true], ['representativeName', '대표자', true], ['businessAddress', '사업장 주소', true], ['complaintAddress', '소비자 불만 처리 주소', false],
  ['mainPhone', '대표 전화', true], ['mainEmail', '대표 이메일', true], ['businessNo', '사업자등록번호 (000-00-00000)', true],
  ['mailOrderReportNo', '통신판매업 신고번호', true], ['reportAgencyName', '신고 기관', false], ['hostingProviderName', '호스팅 제공자', false],
  ['privacyOfficerName', '개인정보 보호책임자', false], ['privacyOfficerContact', '보호책임자 연락처', false], ['escrowProviderName', '구매안전서비스 제공자', false],
  ['escrowConfirmNo', '구매안전서비스 확인 번호', false],
]

function BusinessTab() {
  const [rows, setRows] = useState<BusinessInfo[] | null>(null)
  const [edit, setEdit] = useState<BusinessInfo | null>(null)
  const w = useWork()
  const { setError } = w
  const load = useCallback(() => { fetchBusinessInfos().then(setRows, (e) => setError(errText(e))) }, [setError])
  useEffect(load, [load])
  return (
    <section className="master-section">
      <p className="admin-muted">사이트 하단·주문 확인서에 나오는 정보예요(전자상거래법 표시 사항, <b>검증 필요</b>). 주문이 그때 버전을 가리켜서, 사용 중인 버전은 고치지 않고 새 버전을 만들어요.</p>
      {w.box}
      {edit && (
        <div className="master-form wide">
          <h3>{edit.id == null ? '새 버전 작성' : '작성 중 버전 고치기'}</h3>
          <div className="master-grid">
            {BIZ_FIELDS.map(([k, label, required]) => (
              <label key={k}>{label}{required && ' *'}
                <input value={(edit[k] as string | null) ?? ''} onChange={(e) => setEdit({ ...edit, [k]: e.target.value })} /></label>
            ))}
            <label>적용 시작<input type="datetime-local" value={toInput(edit.startAt)} onChange={(e) => setEdit({ ...edit, startAt: e.target.value })} /></label>
          </div>
          {w.reasonField}
          <div className="master-actions">
            <button type="button" className="btn-main small" disabled={w.busy || !w.reason.trim()}
              onClick={() => w.run(() => saveBusinessInfo(edit.id, { ...edit, startAt: fromInput(toInput(edit.startAt)), reason: w.reason }), () => { setEdit(null); load() })}>작성 중으로 저장</button>
            <button type="button" className="btn-link" onClick={() => setEdit(null)}>닫기</button>
          </div>
        </div>
      )}
      {!edit && w.reasonField}
      <div className="admin-table-wrap">
        <table className="admin-table order-table">
          <thead><tr><th>적용 시작</th><th>상호 · 대표</th><th>주소</th><th>사업자번호 · 통신판매</th><th>상태</th><th>처리</th></tr></thead>
          <tbody>
            {rows?.map((b) => (
              <tr key={b.id}>
                <td data-label="적용 시작">{dt(b.startAt)}</td>
                <td data-label="상호 · 대표">{b.companyName}<br /><small className="admin-muted">{b.representativeName} · {b.mainPhone}</small></td>
                <td data-label="주소">{b.businessAddress}</td>
                <td className="mono" data-label="사업자번호">{b.businessNo}<br /><small>{b.mailOrderReportNo}</small></td>
                <td data-label="상태"><span className="issue-badge">{b.status === 'DRAFT' ? '작성 중' : b.current ? '지금 사용' : isFuture(b.startAt) ? '적용 예정' : '지난 버전'}</span></td>
                <td data-label="처리">
                  {b.status === 'DRAFT' ? <>
                    <button type="button" className="btn-link" onClick={() => setEdit(b)}>고치기</button>
                    <button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()}
                      onClick={() => { if (window.confirm('이 버전을 사용으로 바꿀까요? 바꾸면 고칠 수 없어요')) w.run(() => activateBusinessInfo(b.id!, w.reason), load) }}>사용</button>
                    <button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()} onClick={() => w.run(() => deleteBusinessInfo(b.id!, w.reason), load)}>지우기</button>
                  </> : b.current && <button type="button" className="btn-link" onClick={() => setEdit({ ...b, id: null, status: 'DRAFT', current: false, startAt: tomorrow() })}>새 버전</button>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

// ================================================================ 배송비 · 배송 구역

const FEE_FIELDS: [keyof FeeForm, string][] = [
  ['baseFee', '기본 배송비'], ['freeThreshold', '무료배송 기준 (쿠폰 전 상품 합계)'], ['jejuFee', '제주 추가'], ['remoteFee', '도서산간 추가'],
  ['returnOneWayFee', '반품 편도'], ['exchangeRoundTripFee', '교환 왕복'], ['bounceBackFee', '반송'], ['sizeExchangeFreeCount', '사이즈 교환 무료 횟수 (0~3)'],
]
const ZONE_TYPES: [string, string][] = [['JEJU', '제주'], ['REMOTE', '도서산간'], ['UNAVAILABLE', '배송 불가']]

function FeesTab() {
  const [rows, setRows] = useState<FeePolicy[] | null>(null)
  const [edit, setEdit] = useState<{ original: string | null; f: FeeForm } | null>(null)
  const [zone, setZone] = useState({ type: 'REMOTE', zipFrom: '', zipTo: '', name: '' })
  const w = useWork()
  const { setError } = w
  const load = useCallback(() => { fetchFeePolicies().then(setRows, (e) => setError(errText(e))) }, [setError])
  useEffect(load, [load])
  const toForm = (p: FeePolicy, original: string | null): FeeForm => ({
    startAt: original ? p.startAt : tomorrow(), baseFee: p.baseFee, freeThreshold: p.freeThreshold, jejuFee: p.jejuFee, remoteFee: p.remoteFee,
    returnOneWayFee: p.returnOneWayFee, exchangeRoundTripFee: p.exchangeRoundTripFee, bounceBackFee: p.bounceBackFee, sizeExchangeFreeCount: p.sizeExchangeFreeCount, reason: '',
  })
  return (
    <section className="master-section">
      <p className="admin-muted">새 주문은 시작 일시가 지난 "사용" 정책 중 가장 최근 것으로 배송비를 정하고, 주문이 그 버전을 가리켜요(T12: 사용한 정책·구역은 고치지 않아요).
        새 버전을 만들면 지금 배송 구역이 복사돼요. 반품·교환·반송비는 약관에도 적혀 있어서 바꾸면 약관도 같이 확인해요(<b>검증 필요</b>).</p>
      {w.box}
      {edit && (
        <div className="master-form wide">
          <h3>{edit.original ? '작성 중 버전 고치기' : '새 버전 작성'}</h3>
          <div className="master-grid">
            {!edit.original && <label>시작 일시<input type="datetime-local" value={toInput(edit.f.startAt ?? '')} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, startAt: e.target.value } })} /></label>}
            {FEE_FIELDS.map(([k, label]) => (
              <label key={k}>{label}<input type="number" min={0} value={edit.f[k] as number} onChange={(e) => setEdit({ ...edit, f: { ...edit.f, [k]: Number(e.target.value) } })} /></label>
            ))}
          </div>
          {w.reasonField}
          <div className="master-actions">
            <button type="button" className="btn-main small" disabled={w.busy || !w.reason.trim()}
              onClick={() => w.run(() => saveFeePolicy(edit.original, { ...edit.f, startAt: edit.f.startAt ? fromInput(toInput(edit.f.startAt)) : null, reason: w.reason }),
                () => { setEdit(null); load() })}>작성 중으로 저장</button>
            <button type="button" className="btn-link" onClick={() => setEdit(null)}>닫기</button>
          </div>
        </div>
      )}
      {!edit && w.reasonField}
      {rows?.map((p) => (
        <div key={p.startAt} className="master-policy">
          <div className="master-policy-head">
            <b>{dt(p.startAt)} 시작</b>
            <span className="issue-badge">{p.status === 'DRAFT' ? '작성 중' : p.current ? '지금 사용' : isFuture(p.startAt) ? '적용 예정' : '지난 버전'}</span>
            {p.changeReason && <small className="admin-muted">{p.changeReason}</small>}
            <span className="master-actions">
              {p.status === 'DRAFT' ? <>
                <button type="button" className="btn-link" onClick={() => setEdit({ original: p.startAt, f: toForm(p, p.startAt) })}>금액 고치기</button>
                <button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()}
                  onClick={() => { if (window.confirm('이 정책을 사용으로 바꿀까요? 바꾸면 고칠 수 없어요')) w.run(() => activateFeePolicy(p.startAt, w.reason), load) }}>사용</button>
                <button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()} onClick={() => w.run(() => deleteFeePolicy(p.startAt, w.reason), load)}>지우기</button>
              </> : p.current && <button type="button" className="btn-link" onClick={() => setEdit({ original: null, f: toForm(p, null) })}>새 버전</button>}
            </span>
          </div>
          <p className="master-fees">기본 {won(p.baseFee)} · {won(p.freeThreshold)} 이상 무료 · 제주 +{won(p.jejuFee)} · 도서산간 +{won(p.remoteFee)} · 반품 편도 {won(p.returnOneWayFee)}
            · 교환 왕복 {won(p.exchangeRoundTripFee)} · 반송 {won(p.bounceBackFee)} · 사이즈 교환 무료 {p.sizeExchangeFreeCount}번</p>
          <div className="admin-table-wrap">
            <table className="admin-table order-table">
              <thead><tr><th>구역</th><th>우편번호</th><th>이름</th>{p.status === 'DRAFT' && <th></th>}</tr></thead>
              <tbody>
                {p.zones.length === 0 && <tr><td colSpan={4} className="admin-empty">배송 구역이 없어요.</td></tr>}
                {p.zones.map((z) => (
                  <tr key={z.seq}>
                    <td data-label="구역">{z.typeName}</td>
                    <td className="mono" data-label="우편번호">{z.zipFrom}{z.zipTo !== z.zipFrom && ` ~ ${z.zipTo}`}</td>
                    <td data-label="이름">{z.name}</td>
                    {p.status === 'DRAFT' && <td data-label="처리"><button type="button" className="btn-link" disabled={w.busy || !w.reason.trim()}
                      onClick={() => w.run(() => deleteZone(p.startAt, z.seq, w.reason), load)}>빼기</button></td>}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {p.status === 'DRAFT' && (
            <div className="master-zone-add">
              <select value={zone.type} onChange={(e) => setZone({ ...zone, type: e.target.value })} aria-label="구역 구분">
                {ZONE_TYPES.map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select>
              <input value={zone.zipFrom} maxLength={5} placeholder="시작 우편번호" onChange={(e) => setZone({ ...zone, zipFrom: e.target.value })} />
              <input value={zone.zipTo} maxLength={5} placeholder="끝 (한 곳이면 비움)" onChange={(e) => setZone({ ...zone, zipTo: e.target.value })} />
              <input value={zone.name} maxLength={100} placeholder="이름 (예: 인천 옹진군)" onChange={(e) => setZone({ ...zone, name: e.target.value })} />
              <button type="button" className="btn-sub small" disabled={w.busy || !w.reason.trim() || !zone.zipFrom || !zone.name}
                onClick={() => w.run(() => addZone(p.startAt, { ...zone, reason: w.reason }), () => { setZone({ ...zone, zipFrom: '', zipTo: '', name: '' }); load() })}>구역 넣기</button>
            </div>
          )}
        </div>
      ))}
    </section>
  )
}
