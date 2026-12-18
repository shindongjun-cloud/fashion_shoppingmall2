/**
 * 휴대폰 번호에 '-'를 자동으로 넣어요. 숫자만 남기고 최대 11자리.
 * 010-1234-5678 (11자리) · 011-123-4567 (10자리). 서버는 숫자만 보고 검사해요.
 */
export function formatPhone(raw: string): string {
  const d = raw.replace(/\D/g, '').slice(0, 11)
  if (d.length < 4) return d
  if (d.length < 8) return `${d.slice(0, 3)}-${d.slice(3)}`
  if (d.length < 11) return `${d.slice(0, 3)}-${d.slice(3, 6)}-${d.slice(6)}`
  return `${d.slice(0, 3)}-${d.slice(3, 7)}-${d.slice(7)}`
}
