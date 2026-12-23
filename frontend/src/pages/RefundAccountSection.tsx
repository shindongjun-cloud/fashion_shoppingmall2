import { useCallback, useEffect, useState } from 'react'
import { ApiError, postJson } from '../api/auth'
import { formatPrice } from '../api/product'

// 환불 계좌 입력 (주문 상세, 회원만): 결제 수단으로 돌려 드릴 수 없는 환불·지연배상금이 있으면 본인 명의 계좌를 받아요.
// 예금주가 회원 이름과 같아야 해요. 계좌번호는 암호화해 보관하고 송금 30일 뒤 지워요
type Needed = { refundNo: string; orderNo: string; refundType: string; amount: number; requestCount: number; holderResult: string | null;
  bankCode: string | null; accountMasked: string | null }

const BANKS: [string, string][] = [
  ['KB', 'KB국민은행'], ['SHINHAN', '신한은행'], ['WOORI', '우리은행'], ['HANA', '하나은행'], ['NH', 'NH농협은행'], ['IBK', 'IBK기업은행'],
  ['KAKAO', '카카오뱅크'], ['TOSS', '토스뱅크'], ['K', '케이뱅크'], ['SC', 'SC제일은행'], ['BUSAN', '부산은행'], ['POST', '우체국'],
]

export default function RefundAccountSection({ orderNo }: { orderNo: string }) {
  const [rows, setRows] = useState<Needed[]>([])
  const [form, setForm] = useState({ bankCode: 'KB', accountNo: '', holder: '' })
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const load = useCallback(() => {
    fetch('/api/me/refund-accounts', { credentials: 'include' })
      .then((r) => (r.ok ? r.json() : []))
      .then((all: Needed[]) => setRows(all.filter((n) => n.orderNo === orderNo)), () => setRows([]))
  }, [orderNo])
  useEffect(() => { load() }, [load])
  if (rows.length === 0) return msg ? <p className="welcome">{msg.text}</p> : null

  const submit = async (refundNo: string) => {
    setBusy(true)
    setMsg(null)
    try {
      const r = await postJson<{ result: string; message: string }>(`/api/me/refund-accounts/${encodeURIComponent(refundNo)}`, form)
      setMsg({ ok: r.result === 'MATCHED', text: r.message })
      if (r.result === 'MATCHED') setForm({ ...form, accountNo: '' })
      load()
    } catch (e) {
      setMsg({ ok: false, text: e instanceof ApiError ? e.message : '저장하지 못했어요' })
    } finally { setBusy(false) }
  }

  return (
    <section className="refund-account">
      <h2>환불받을 계좌를 알려 주세요</h2>
      <p className="muted">결제 수단으로 바로 돌려 드릴 수 없는 환불이 있어요. 본인 명의 계좌를 넣어 주시면 확인 후 송금해 드려요.
        계좌를 넣기 전까지의 기간은 환불이 늦어진 기간에서 빼요.</p>
      {msg && <p className={msg.ok ? 'welcome' : 'form-error'}>{msg.text}</p>}
      {rows.map((n) => (
        <div key={n.refundNo} className="refund-account-box">
          <p><b>{formatPrice(n.amount)}</b> <small className="muted">{n.refundType === 'DELAY_COMPENSATION' ? '지연배상금' : '환불'} · {n.refundNo}</small></p>
          {n.holderResult === 'MISMATCHED' && <p className="form-error">지난번에 넣은 계좌({n.accountMasked})의 예금주가 회원 이름과 달라요. 본인 명의 계좌를 넣어 주세요.</p>}
          <div className="refund-account-form">
            <label>은행 <select value={form.bankCode} onChange={(e) => setForm({ ...form, bankCode: e.target.value })}>
              {BANKS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
            </select></label>
            <label>계좌번호 <input inputMode="numeric" autoComplete="off" value={form.accountNo} maxLength={20}
              onChange={(e) => setForm({ ...form, accountNo: e.target.value })} placeholder="- 없이 숫자만" /></label>
            <label>예금주 <input value={form.holder} maxLength={30} onChange={(e) => setForm({ ...form, holder: e.target.value })} placeholder="회원 이름과 같아야 해요" /></label>
            <button type="button" className="btn-dark" disabled={busy || !form.accountNo.trim() || !form.holder.trim()} onClick={() => void submit(n.refundNo)}>계좌 저장</button>
          </div>
        </div>
      ))}
    </section>
  )
}
