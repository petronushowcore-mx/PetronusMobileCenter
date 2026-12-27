import { useMemo, useState } from 'react'
import { BarChart3, Droplets, Scale } from 'lucide-react'
import { useI18n } from '@/i18n/context'
import { localDateKey } from '@/lib/nutrition'
import { buildStats } from '@/lib/stats'
import type { BodyLog, Goals, Meal, Settings } from '@/types/nutrition'

const RANGES = [7, 30] as const

export default function StatsView({ meals, body, goals, settings }: { meals: Meal[]; body: BodyLog; goals: Goals; settings: Settings }) {
  const { t, amount } = useI18n()
  const [range, setRange] = useState<(typeof RANGES)[number]>(7)
  const stats = useMemo(() => buildStats(meals, body, goals, range, localDateKey()), [meals, body, goals, range])
  const max = Math.max(goals.calories * 1.25, ...stats.days.map((day) => day.calories), 1)
  const W = 320
  const H = 150
  const barW = W / stats.days.length
  const goalY = H - (goals.calories / max) * H
  const weights = stats.days.map((day, index) => ({ index, kg: day.weight })).filter((point): point is { index: number; kg: number } => typeof point.kg === 'number')
  const minKg = Math.min(...weights.map((point) => point.kg)) - 1
  const maxKg = Math.max(...weights.map((point) => point.kg)) + 1
  const weightPath = weights.map((point, i) => `${i ? 'L' : 'M'}${(point.index + 0.5) * barW},${H - ((point.kg - minKg) / (maxKg - minKg || 1)) * H}`).join(' ')
  const shortDay = (date: string) => new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'numeric' }).format(new Date(`${date}T12:00:00`))

  return (
    <main className="stats-page page-shell">
      <section className="page-intro">
        <div><span className="overline">{t('stats.overline')}</span><h1>{t('stats.title')}</h1><p>{t('stats.subtitle')}</p></div>
        <div className="segmented stats-range" role="group" aria-label={t('stats.rangeLabel')}>
          {RANGES.map((value) => <button key={value} className={range === value ? 'active' : ''} aria-pressed={range === value} onClick={() => setRange(value)}>{t('stats.days', { count: value })}</button>)}
        </div>
      </section>

      <section className="stats-cards">
        <div className="stat-card"><span>{t('stats.avgKcal')}</span><strong>{stats.average.calories}</strong><em>{t('stats.ofGoal', { goal: goals.calories })}</em></div>
        <div className="stat-card"><span>{t('stats.loggedDays')}</span><strong>{stats.loggedDays}<small> / {range}</small></strong><em>{t('stats.overGoal', { count: stats.daysOverGoal })}</em></div>
        <div className="stat-card"><span>{t('stats.avgMacros')}</span><strong className="stat-macros">{t('macro.shortLine', { p: stats.average.protein, f: stats.average.fat, c: stats.average.carbs })}</strong><em>{t('stats.perLoggedDay')}</em></div>
        <div className="stat-card"><span><Droplets size={14} /> {t('stats.avgWater')}</span><strong>{stats.water.average}<small> {t('unit.ml')}</small></strong><em>{t('stats.ofGoal', { goal: settings.waterGoal })}</em></div>
      </section>

      <section className="chart-card">
        <h2><BarChart3 size={18} /> {t('stats.kcalChart')}</h2>
        {stats.loggedDays === 0 ? <p className="chart-empty">{t('stats.empty')}</p> : (
          <svg className="kcal-chart" viewBox={`0 0 ${W} ${H + 18}`} role="img" aria-label={t('stats.kcalChartLabel', { avg: stats.average.calories, goal: goals.calories })}>
            {stats.days.map((day, index) => {
              const h = (day.calories / max) * H
              return <rect key={day.date} className={day.calories > goals.calories ? 'bar over' : 'bar'} x={index * barW + barW * 0.15} y={H - h} width={barW * 0.7} height={Math.max(0, h)} rx={Math.min(4, barW * 0.2)} />
            })}
            <line className="goal-line" x1={0} x2={W} y1={goalY} y2={goalY} />
            {stats.days.map((day, index) => (range === 7 || index % 5 === 0 || index === stats.days.length - 1) && <text key={day.date} x={(index + 0.5) * barW} y={H + 14} textAnchor="middle">{shortDay(day.date)}</text>)}
          </svg>
        )}
        <p className="chart-legend"><i className="legend-bar" /> {t('stats.legendKcal')} <i className="legend-goal" /> {t('stats.legendGoal')}</p>
      </section>

      <section className="chart-card">
        <h2><Scale size={18} /> {t('stats.weightChart')}</h2>
        {weights.length < 2 ? <p className="chart-empty">{t('stats.weightEmpty')}</p> : (
          <>
            <svg className="weight-chart" viewBox={`0 0 ${W} ${H}`} role="img" aria-label={t('stats.weightChartLabel', { first: amount(stats.weight.first ?? 0), last: amount(stats.weight.last ?? 0) })}>
              <path className="weight-line" d={weightPath} />
              {weights.map((point) => <circle key={point.index} className="weight-dot" cx={(point.index + 0.5) * barW} cy={H - ((point.kg - minKg) / (maxKg - minKg || 1)) * H} r={3} />)}
            </svg>
            <p className="chart-legend">{t('stats.weightChange', { change: `${(stats.weight.change ?? 0) > 0 ? '+' : ''}${amount(stats.weight.change ?? 0)}` })}</p>
          </>
        )}
      </section>
    </main>
  )
}
