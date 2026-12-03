import { Link } from 'react-router'

export default function NotFoundPage({ message = '찾는 페이지가 없어요' }: { message?: string }) {
  return (
    <div className="empty">
      <p>{message}</p>
      <Link to="/">처음 화면으로</Link>
    </div>
  )
}
