import { useRef, useState } from 'react'

/** 자주 쓰는 배송 요청 (택배 기사님께 송장으로 전달돼요) */
const DELIVERY_PRESETS = [
  '배송 전에 미리 연락 바랍니다.',
  '부재 시 경비실에 맡겨 주세요.',
  '부재 시 문 앞에 놓아 주세요.',
  '빠른 배송 부탁드립니다.',
  '택배함에 보관해 주세요.',
]
const DELIVERY_REQUEST_MAX = 100   // 서버 OrderService.DELIVERY_REQUEST_MAX와 같아요
const CUSTOM = '__custom'

/**
 * 배송 요청 사항: 목록에서 고르거나 [직접 입력]. value는 실제로 저장할 글자('' = 요청 없음).
 * 바깥 값이 통째로 바뀌는 곳(배송지 바꾸기)에서는 key를 바꿔서 새로 그려요.
 */
export default function DeliveryRequestSelect({ value, onChange }: { value: string; onChange: (v: string) => void }) {
  const [custom, setCustom] = useState(value !== '' && !DELIVERY_PRESETS.includes(value))
  const inputRef = useRef<HTMLInputElement>(null)
  return (
    <div className="delivery-request">
      <select aria-label="배송 요청 사항" value={custom ? CUSTOM : value}
              onChange={(e) => {
                const v = e.target.value
                if (v === CUSTOM) { setCustom(true); onChange(''); setTimeout(() => inputRef.current?.focus(), 0) }
                else { setCustom(false); onChange(v) }
              }}>
        <option value="">-- 메시지 선택 (선택 사항) --</option>
        {DELIVERY_PRESETS.map((p) => <option key={p} value={p}>{p}</option>)}
        <option value={CUSTOM}>직접 입력</option>
      </select>
      {custom && (
        <div className="delivery-request-custom">
          <input ref={inputRef} value={value} maxLength={DELIVERY_REQUEST_MAX} aria-label="배송 요청 직접 입력"
                 placeholder="예: 공동현관 비밀번호 1234#" onChange={(e) => onChange(e.target.value)} />
          <span className="hint small">{value.length}/{DELIVERY_REQUEST_MAX}</span>
        </div>
      )}
    </div>
  )
}
