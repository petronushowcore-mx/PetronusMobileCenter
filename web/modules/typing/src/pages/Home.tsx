import { ArrowRight, BrainCircuit, Clock3, Crosshair, Flame, Gauge, Keyboard, Sparkles } from 'lucide-react'
import { Link } from 'react-router'
import { Area, AreaChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { useAppState } from '@/hooks/useAppState'
import { aggregate, dailySeries, dateKey, periodDelta, practiceDayStreak, speedTrend, weakKeys } from '@/lib/analytics'
import { displayKey } from '@/lib/metrics'
import { nextLesson, sessionLabel } from '@/data/lessons'
import { StatCard } from '@/components/StatCard'
import '../App.css'

export default function Home() {
  const { state } = useAppState()
  const lesson = nextLesson(state, state.settings.layout)
  const today = state.sessions.filter((session) => dateKey(session.endedAt) === dateKey(new Date()))
  const todayStats = aggregate(today)
  const recent = [...state.sessions].sort((a, b) => b.endedAt.localeCompare(a.endedAt)).slice(0, 6)
  const trend = speedTrend(state.sessions)
  const delta = periodDelta(state.sessions)
  const week = dailySeries(state.sessions, 7)
  const weak = weakKeys(state.sessions.slice(-10), 4)
  const dayStreak = practiceDayStreak(state.sessions)
  const dailyGoal = 15
  const todayMinutes = Math.round(todayStats.activeMs / 6000) / 10
  const goalPercent = Math.min(100, Math.round((todayMinutes / dailyGoal) * 100))

  return (
    <div className="page home-page">
      <section className="home-hero">
        <div>
          <span className="section-tag"><Sparkles size={15} />{state.sessions.length ? 'Your next session' : 'Touch typing basics'}</span>
          <h1>{state.sessions.length ? 'Keep your rhythm going.' : 'Start with your fingers on the home row.'}</h1>
          <p>Practice without looking at the keyboard. Short lessons and progress charts help you focus on the keys you find hardest.</p>
        </div>
        <div className="hero-actions">
          <Link className="button primary" to={`/practice/${lesson.id}`}><Keyboard size={19} />{state.sessions.length ? 'Continue' : 'Start lesson'}<ArrowRight size={18} /></Link>
          <Link className="button ghost" to="/practice/adaptive"><BrainCircuit size={18} />Adaptive practice</Link>
        </div>
      </section>

      <section className="stats-grid" aria-label="Daily summary">
        <StatCard label="Today" value={todayStats.wpm} unit="wpm" icon={Gauge} accent detail={delta.wpm ? `${delta.wpm > 0 ? '+' : ''}${delta.wpm} vs. the previous 7 days` : 'Your first session sets your baseline'} />
        <StatCard label="Accuracy" value={todayStats.accuracy || 0} unit="%" icon={Crosshair} detail={`${todayStats.errors} errors today`} />
        <StatCard label="Active time" value={todayMinutes} unit="min" icon={Clock3} detail={`Daily goal — ${dailyGoal} minutes`} />
        <StatCard label="Daily streak" value={dayStreak} unit={dayStreak === 1 ? 'day' : 'days'} icon={Flame} detail={`Best streak — ${todayStats.bestStreak} characters`} />
      </section>

      <section className="dashboard-grid">
        <article className="panel chart-panel">
          <div className="panel-heading"><div><span>Trends</span><h2>Weekly speed</h2></div><strong className={trend.wpmPerWeek >= 0 ? 'positive' : 'negative'}>{trend.samples >= 2 ? `${trend.wpmPerWeek > 0 ? '+' : ''}${trend.wpmPerWeek} wpm per week` : 'Finish two sessions to see a trend'}</strong></div>
          <div className="chart-box" aria-label="Typing speed over seven days">
            <ResponsiveContainer width="100%" height="100%">
              <AreaChart data={week} margin={{ top: 16, right: 8, left: -24, bottom: 0 }}>
                <defs><linearGradient id="speedFill" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stopColor="var(--lime)" stopOpacity={0.32} /><stop offset="100%" stopColor="var(--lime)" stopOpacity={0} /></linearGradient></defs>
                <XAxis dataKey="label" axisLine={false} tickLine={false} tick={{ fill: 'var(--muted-text)', fontSize: 12 }} />
                <YAxis axisLine={false} tickLine={false} tick={{ fill: 'var(--muted-text)', fontSize: 12 }} allowDecimals={false} />
                <Tooltip contentStyle={{ background: 'var(--surface-raised)', border: '1px solid var(--line)', borderRadius: 12, color: 'var(--text)' }} formatter={(value) => [`${value} wpm`, 'Speed']} labelFormatter={(label) => `Date — ${label}`} />
                <Area type="monotone" dataKey="wpm" stroke="var(--lime)" strokeWidth={2.5} fill="url(#speedFill)" connectNulls />
              </AreaChart>
            </ResponsiveContainer>
          </div>
        </article>

        <article className="panel goal-panel">
          <div className="panel-heading"><div><span>Consistency</span><h2>Daily goal</h2></div></div>
          <div className="goal-ring" style={{ '--goal': `${goalPercent * 3.6}deg` } as React.CSSProperties}><div><strong>{goalPercent}%</strong><span>{todayMinutes} of {dailyGoal} min</span></div></div>
          <p>{goalPercent >= 100 ? 'You hit your goal. Well done!' : `Just ${Math.max(0, Math.ceil(dailyGoal - todayMinutes))} more minutes to go.`}</p>
        </article>
      </section>

      <section className="dashboard-grid lower-grid">
        <article className="panel">
          <div className="panel-heading"><div><span>Your focus</span><h2>Keys slowing you down</h2></div><Link to="/practice/adaptive" className="text-link">Practice <ArrowRight size={15} /></Link></div>
          {weak.length ? <div className="weak-key-list">{weak.map((item) => <div key={item.key} className="weak-key-row"><kbd>{displayKey(item.key)}</kbd><div><strong>{item.errorRate}% error rate</strong><span>{item.latencyMs} ms average delay</span></div><div className="error-meter"><i style={{ width: `${Math.min(100, item.errorRate * 4)}%` }} /></div></div>)}</div> : <div className="empty-inline"><Crosshair size={24} /><p>After a few sessions, this panel will show which keys need more practice.</p></div>}
        </article>
        <article className="panel next-lesson-panel">
          <span className="lesson-number">{String(lesson.level).padStart(2, '0')}</span>
          <div><span>Next lesson · {lesson.layout.toUpperCase()}</span><h2>{lesson.title}</h2><p>{lesson.subtitle}</p></div>
          <div className="lesson-target"><span>Goal</span><strong>{lesson.targetWpm} wpm · {lesson.minAccuracy}%</strong></div>
          <Link className="button primary" to={`/practice/${lesson.id}`}>Start <ArrowRight size={18} /></Link>
        </article>
      </section>

      <section className="panel recent-panel">
        <div className="panel-heading"><div><span>History</span><h2>Recent sessions</h2></div><Link className="text-link" to="/stats">View progress <ArrowRight size={15} /></Link></div>
        {recent.length ? <div className="table-scroll"><table><thead><tr><th>Mode</th><th>Date</th><th>Speed</th><th>Accuracy</th><th>Time</th><th>Streak</th></tr></thead><tbody>{recent.map((session) => <tr key={session.id}><td><strong>{session.lessonTitle ?? sessionLabel(session.mode)}</strong></td><td>{new Date(session.endedAt).toLocaleDateString('en-GB', { day: 'numeric', month: 'short' })}</td><td>{session.wpm} wpm</td><td>{session.accuracy}%</td><td>{Math.round(session.activeMs / 6000) / 10} min</td><td>{session.bestStreak}</td></tr>)}</tbody></table></div> : <div className="empty-state"><Keyboard size={30} /><h3>No completed sessions yet</h3><p>Start on the home row. It takes just a few minutes.</p><Link className="button secondary" to={`/practice/${lesson.id}`}>Go to the first lesson</Link></div>}
      </section>
    </div>
  )
}
