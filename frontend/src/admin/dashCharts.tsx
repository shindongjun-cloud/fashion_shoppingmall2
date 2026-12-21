import { useEffect, useRef, useState, type ReactNode } from 'react'
import type { OverviewPoint, Share } from '../api/stats'
import { average, shortWon } from './dashUtil'

// 메인 대시보드 그래프 (차트 라이브러리 없이 SVG로 직접 그려요)
// 색: 이번 기간 = 파랑(시리즈 1번), 지난 기간 = 회색 선, 분류·결제 수단 = 정해진 순서의 색 5개 + 나머지는 "기타"(회색)

const SERIES = ['#257de0', '#f47230', '#00b894', '#f2a600', '#ee7fac']
const OTHER = '#b8bec8'
const won = (n: number) => n.toLocaleString('ko-KR')

/** 보기 좋은 축 최댓값과 눈금 (1·2·5 단위) */
function niceTicks(max: number, count = 4) {
  if (max <= 0) return { top: 1, ticks: [0] }
  const raw = max / count
  const pow = 10 ** Math.floor(Math.log10(raw))
  const step = [1, 2, 5, 10].map((m) => m * pow).find((s) => s >= raw) ?? raw
  const top = Math.ceil(max / step) * step
  const ticks: number[] = []
  for (let v = 0; v <= top + 1e-9; v += step) ticks.push(v)
  return { top, ticks }
}

/** 상자 너비를 재요 (창 크기가 바뀌면 다시 그려요) */
function useWidth<T extends HTMLElement>() {
  const ref = useRef<T>(null)
  const [w, setW] = useState(0)
  useEffect(() => {
    const el = ref.current
    if (!el) return
    const ro = new ResizeObserver(() => setW(el.clientWidth))
    ro.observe(el)
    setW(el.clientWidth)
    return () => ro.disconnect()
  }, [])
  return [ref, w] as const
}

type Tip = { x: number; y: number; body: ReactNode } | null

function Tooltip({ tip }: { tip: Tip }) {
  if (!tip) return null
  return <div className="viz-tip" style={{ left: tip.x, top: tip.y }} role="status">{tip.body}</div>
}

/**
 * 막대(이번 기간) + 선(지난 기간 전체) + 점선(이번 기간 평균).
 * 아직 오지 않은 칸은 막대가 없어요. 마우스를 올리면 그 칸의 두 값을 보여 줘요.
 */
export function TrendChart({ points, unit, curName, prevName }: { points: OverviewPoint[]; unit: string; curName: string; prevName: string }) {
  const [ref, width] = useWidth<HTMLDivElement>()
  const [tip, setTip] = useState<Tip>(null)
  const [hover, setHover] = useState<number | null>(null)
  const H = 230, padL = 52, padR = 12, padT = 14, padB = 26
  const showPrev = points.some((p) => (p.prev ?? 0) > 0)
  const avg = average(points)
  const { top, ticks } = niceTicks(Math.max(1, ...points.map((p) => Math.max(p.cur ?? 0, showPrev ? p.prev ?? 0 : 0))))
  const plotW = Math.max(0, width - padL - padR)
  const slot = points.length ? plotW / points.length : 0
  const barW = Math.max(2, Math.min(28, slot - 2))   // 막대 사이 2px 이상 띄워요
  const y = (v: number) => padT + (H - padT - padB) * (1 - v / top)
  const cx = (i: number) => padL + slot * i + slot / 2
  const step = points.length > 24 ? 5 : points.length > 12 ? 3 : 1   // 아래 글자가 겹치지 않게 건너뛰어요
  // 지난 기간 선: 지난 기간에 없는 날(예: 11월 31일)은 건너뛰어요
  const linePath = points.map((p, i) => (p.prev === null ? '' : `${i && points[i - 1].prev !== null ? 'L' : 'M'}${cx(i).toFixed(1)},${y(p.prev).toFixed(1)}`)).join('')

  const show = (i: number) => {
    const p = points[i]
    setHover(i)
    setTip({
      x: Math.min(Math.max(cx(i), 90), width - 90), y: Math.max(y(Math.max(p.cur ?? 0, showPrev ? p.prev ?? 0 : 0)) - 10, 10),
      body: (
        <>
          <b>{p.label}{unit}</b>
          <span><i className="sw" style={{ background: SERIES[0] }} />{curName} {p.cur === null ? '아직 전' : `${won(p.cur)}원`}</span>
          {showPrev && <span><i className="sw line" />{prevName} {p.prev === null ? '그날 없음' : `${won(p.prev)}원`}</span>}
        </>
      ),
    })
  }

  return (
    <div className="viz-wrap" ref={ref} onMouseLeave={() => { setTip(null); setHover(null) }}>
      {width > 0 && (
        <svg width={width} height={H} role="img" aria-label={`${curName} 실결제 그래프`}>
          {ticks.map((t) => (
            <g key={t}>
              <line x1={padL} x2={width - padR} y1={y(t)} y2={y(t)} className="viz-grid" />
              <text x={padL - 8} y={y(t) + 4} className="viz-axis" textAnchor="end">{shortWon(t)}</text>
            </g>
          ))}
          {points.map((p, i) => {
            if (p.cur === null || p.cur <= 0) return null
            const x = cx(i) - barW / 2, yt = y(p.cur), yb = y(0), r = Math.min(4, barW / 2, yb - yt)
            // 위쪽 모서리만 둥글게(4px), 바닥은 축에 붙여요
            return (
              <path key={p.label} className={hover === i ? 'viz-bar on' : 'viz-bar'} fill={SERIES[0]}
                d={`M${x},${yb}V${yt + r}Q${x},${yt} ${x + r},${yt}H${x + barW - r}Q${x + barW},${yt} ${x + barW},${yt + r}V${yb}Z`} />
            )
          })}
          {showPrev && <path d={linePath} className="viz-prev" />}
          {avg > 0 && <line x1={padL} x2={width - padR} y1={y(avg)} y2={y(avg)} className="viz-avg" />}
          {points.map((p, i) => (i % step === 0 || i === points.length - 1) && (
            <text key={p.label} x={cx(i)} y={H - 8} className="viz-axis" textAnchor="middle">{p.label}</text>
          ))}
          {/* 마우스 감지 칸: 막대보다 넓게(칸 전체) */}
          {points.map((p, i) => (
            <rect key={p.label} x={padL + slot * i} y={padT} width={slot} height={H - padT - padB} fill="transparent"
              onMouseEnter={() => show(i)} onFocus={() => show(i)} tabIndex={-1} />
          ))}
        </svg>
      )}
      <Tooltip tip={tip} />
    </div>
  )
}

/** 비율: 1% 미만은 소수 한 자리(0.2%), 그 밖은 정수 */
const pctOf = (v: number, total: number) => {
  const x = (v / total) * 100
  return x > 0 && x < 1 ? `${x.toFixed(1)}%` : `${Math.round(x)}%`
}

/** 6개 이상이면 5개 + 기타로 묶어요 (색을 새로 만들지 않아요) */
function fold(items: Share[]) {
  const pos = items.filter((s) => s.amount > 0)
  if (pos.length <= SERIES.length) return pos.map((s, i) => ({ ...s, color: SERIES[i] }))
  const head = pos.slice(0, SERIES.length - 1).map((s, i) => ({ ...s, color: SERIES[i] }))
  const rest = pos.slice(SERIES.length - 1).reduce((a, s) => a + s.amount, 0)
  return [...head, { name: '기타', amount: rest, color: OTHER }]
}

/** 도넛 + 옆 범례(이름·금액·비율). 범례가 있어서 색만으로 구별하지 않아도 돼요 */
export function Donut({ items, label }: { items: Share[]; label: string }) {
  const [tip, setTip] = useState<Tip>(null)
  const [hover, setHover] = useState<number | null>(null)
  const rows = fold(items)
  const total = rows.reduce((a, s) => a + s.amount, 0)
  if (total === 0) return <p className="admin-muted">이 기간에는 아직 결제가 없어요.</p>
  const R = 64, r = 40, C = 80
  const arc = (a0: number, a1: number) => {
    const big = a1 - a0 > Math.PI ? 1 : 0
    const p = (rad: number, a: number) => `${(C + rad * Math.sin(a)).toFixed(2)},${(C - rad * Math.cos(a)).toFixed(2)}`
    return `M${p(R, a0)}A${R},${R} 0 ${big} 1 ${p(R, a1)}L${p(r, a1)}A${r},${r} 0 ${big} 0 ${p(r, a0)}Z`
  }
  // 조각마다 시작·끝 각도를 미리 계산해요
  const segs = rows.reduce<{ a0: number; a1: number }[]>((out, s) => {
    const a0 = out.length ? out[out.length - 1].a1 : 0
    return [...out, { a0, a1: a0 + (s.amount / total) * Math.PI * 2 }]
  }, [])
  return (
    <div className="donut" onMouseLeave={() => { setTip(null); setHover(null) }}>
      <div className="viz-wrap donut-svg">
        <svg width={C * 2} height={C * 2} role="img" aria-label={label}>
          {rows.length === 1 ? (
            <circle cx={C} cy={C} r={(R + r) / 2} fill="none" stroke={rows[0].color} strokeWidth={R - r} />
          ) : rows.map((s, i) => {
            const { a0, a1 } = segs[i]
            const mid = (a0 + a1) / 2
            return (
              <path key={s.name} d={arc(a0, a1)} fill={s.color} className={hover === i ? 'donut-seg on' : 'donut-seg'}
                onMouseEnter={() => {
                  setHover(i)
                  setTip({ x: C + 70 * Math.sin(mid), y: C - 70 * Math.cos(mid), body: <><b>{s.name}</b><span>{won(s.amount)}원 · {pctOf(s.amount, total)}</span></> })
                }} />
            )
          })}
          <text x={C} y={C - 2} textAnchor="middle" className="donut-total">{shortWon(total)}</text>
          <text x={C} y={C + 15} textAnchor="middle" className="viz-axis">합계(원)</text>
        </svg>
        <Tooltip tip={tip} />
      </div>
      <ul className="donut-legend">
        {rows.map((s, i) => (
          <li key={s.name} className={hover === i ? 'on' : ''} onMouseEnter={() => setHover(i)} onMouseLeave={() => setHover(null)}>
            <i className="sw" style={{ background: s.color }} />
            <span className="nm">{s.name}</span>
            <span className="pct">{pctOf(s.amount, total)}</span>
            <span className="amt">{won(s.amount)}원</span>
          </li>
        ))}
      </ul>
    </div>
  )
}
