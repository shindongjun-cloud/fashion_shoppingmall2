// 메인 대시보드 도우미 (그래프 파일과 나눠서 화면 새로고침이 잘 되게 해요)
import type { OverviewPoint } from '../api/stats'

/** 축 눈금용 짧은 금액: 1억 2천만 → 1.2억, 3,400,000 → 340만 */
export function shortWon(n: number) {
  if (n >= 100_000_000) return `${+(n / 100_000_000).toFixed(1)}억`
  if (n >= 10_000) return `${Math.round(n / 10_000).toLocaleString('ko-KR')}만`
  return n.toLocaleString('ko-KR')
}

/** 지나간 칸의 평균 (범례에 보여 줘요) */
export const average = (points: OverviewPoint[]) => {
  const e = points.filter((p) => p.cur !== null)
  return e.length ? Math.round(e.reduce((a, p) => a + (p.cur ?? 0), 0) / e.length) : 0
}
