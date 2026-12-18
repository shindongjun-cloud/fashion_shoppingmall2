// 로그인 수단 코드 → 화면 글자
export const LOGIN_TYPE: Record<string, string> = { OWN: '아이디', NAVER: '네이버', KAKAO: '카카오', GOOGLE: '구글' }
export const loginTypes = (v: string | null) => (v ?? '').split(',').map((s) => LOGIN_TYPE[s.trim()] ?? s.trim()).filter(Boolean).join(', ') || '-'
