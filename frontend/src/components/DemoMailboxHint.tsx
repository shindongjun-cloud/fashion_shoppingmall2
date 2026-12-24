// 데모: 메일·문자는 실제로 보내지 않고 Mailpit 데모 메일함(내 PC의 http://localhost:8025)으로 가요.
// 2026-12-24 보안 점검 뒤 인증번호를 화면에 보여 주지 않아요(화면에 보이면 남의 계정을 빼앗을 수 있어요) → 메일함에서 봐요
export default function DemoMailboxHint({ what = '인증번호' }: { what?: string }) {
  return (
    <small className="field-info">
      데모라 실제로 보내지 않아요. {what}는 <a href="http://localhost:8025" target="_blank" rel="noreferrer">데모 메일함</a>에서 확인해 주세요.
    </small>
  )
}
