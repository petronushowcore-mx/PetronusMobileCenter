import { useEffect, useMemo, useState } from 'react'
import { Activity, ArrowDownRight, ArrowUpRight, Braces, Clock3, Download, FileJson, FolderOpen, Gauge, Lightbulb, TrendingUp } from 'lucide-react'
import { Bar, BarChart, CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { toast } from 'sonner'
import { useAppState } from '@/hooks/useAppState'
import { aggregate, dailySeries, periodDelta, speedTrend, weakKeys } from '@/lib/analytics'
import { displayKey } from '@/lib/metrics'
import { exportFile, getDesktopInfo, openLogs, sessionsToCsv } from '@/lib/storage'
import { sessionLabel } from '@/data/lessons'
import { StatCard } from '@/components/StatCard'
import type { DesktopInfo } from '@/types'

export default function Stats() {
  const { state } = useAppState()
  const [period, setPeriod] = useState(30)
  const [info, setInfo] = useState<DesktopInfo | null>(null)
  const [exporting, setExporting] = useState(false)
  useEffect(() => { getDesktopInfo().then(setInfo) }, [])
  const filtered = useMemo(() => period === 0 ? state.sessions : state.sessions.filter((session) => Date.now() - new Date(session.endedAt).getTime() <= period * 86400000), [state.sessions, period])
  const summary = aggregate(filtered)
  const chart = dailySeries(state.sessions, period === 0 ? 30 : period)
  const trend = speedTrend(state.sessions)
  const delta = periodDelta(state.sessions)
  const keys = weakKeys(filtered, 10)
  const recent = [...filtered].sort((a, b) => b.endedAt.localeCompare(a.endedAt)).slice(0, 12)
  const confusions = Object.entries(filtered.reduce<Record<string, number>>((all, session) => {
    Object.entries(session.confusions || {}).forEach(([key, count]) => { all[key] = (all[key] || 0) + count })
    return all
  }, {})).sort((a, b) => b[1] - a[1]).slice(0, 5)
  const nextGoal = [20, 30, 40, 50, 60, 80].find((goal) => goal > summary.wpm)
  const forecastWeeks = nextGoal && trend.wpmPerWeek > 0 ? Math.max(1, Math.ceil((nextGoal - summary.wpm) / trend.wpmPerWeek)) : null

  const doExport = async (format: 'json' | 'csv') => {
    setExporting(true)
    try {
      const content = format === 'json' ? JSON.stringify({ schema: 'klavish.export.v1', exportedAt: new Date().toISOString(), state }, null, 2) : sessionsToCsv(state.sessions)
      const path = await exportFile(format, content)
      if (path) toast.success(format === 'json' ? 'JSON exported' : 'CSV exported', { description: path })
    } catch (error) { toast.error('Export failed', { description: String(error) }) }
    finally { setExporting(false) }
  }

  return (
    <div className="page stats-page">
      <header className="page-header"><div><span className="section-tag">Your statistics</span><h1>Typing progress</h1><p>Speed uses active typing time. Pauses longer than three seconds between keystrokes are excluded.</p></div><div className="segmented" aria-label="Time period">{[7, 30, 0].map((value) => <button key={value} className={period === value ? 'selected' : ''} onClick={() => setPeriod(value)}>{value ? `${value} days` : 'All time'}</button>)}</div></header>

      <section className="stats-grid">
        <StatCard label="Speed" value={summary.wpm} unit="wpm" icon={Gauge} accent detail={delta.wpm ? `${delta.wpm > 0 ? '+' : ''}${delta.wpm} over 7 days` : 'No change yet'} />
        <StatCard label="Accuracy" value={summary.accuracy} unit="%" icon={Activity} detail={`${summary.correct} correct characters`} />
        <StatCard label="Practice" value={Math.round(summary.activeMs / 6000) / 10} unit="min" icon={Clock3} detail={`${summary.sessions} completed sessions`} />
        <StatCard label="Improvement" value={trend.samples >= 2 ? `${trend.wpmPerWeek > 0 ? '+' : ''}${trend.wpmPerWeek}` : '—'} unit={trend.samples >= 2 ? 'wpm/week' : ''} icon={TrendingUp} detail={`Based on ${trend.samples} full attempts`} />
      </section>

      <section className="insight-strip">
        <Lightbulb size={23} />
        <div><strong>{trend.samples < 2 ? 'Establishing your baseline' : trend.wpmPerWeek > 0.5 ? 'Your speed is rising steadily' : trend.wpmPerWeek < -0.5 ? 'Your pace has slowed' : 'Your pace is steady'}</strong><p>{trend.samples < 2 ? 'Finish at least two sessions longer than ten seconds to see a trend.' : forecastWeeks ? `At this pace, you could reach ${nextGoal} wpm in about ${forecastWeeks} weeks. This is an estimate.` : 'Try a different text or slow down to focus on accuracy.'}</p></div>
      </section>

      <section className="stats-charts">
        <article className="panel chart-panel"><div className="panel-heading"><div><span>Session by session</span><h2>Speed and accuracy</h2></div></div><div className="chart-box tall"><ResponsiveContainer width="100%" height="100%"><LineChart data={chart} margin={{ top: 16, right: 12, left: -20, bottom: 0 }}><CartesianGrid stroke="var(--line)" vertical={false} /><XAxis dataKey="label" axisLine={false} tickLine={false} tick={{ fill: 'var(--muted-text)', fontSize: 12 }} /><YAxis yAxisId="wpm" axisLine={false} tickLine={false} tick={{ fill: 'var(--muted-text)', fontSize: 12 }} /><YAxis yAxisId="accuracy" orientation="right" domain={[0, 100]} hide /><Tooltip contentStyle={{ background: 'var(--surface-raised)', border: '1px solid var(--line)', borderRadius: 12 }} /><Line yAxisId="wpm" type="monotone" dataKey="wpm" name="WPM" stroke="var(--lime)" strokeWidth={2.5} dot={false} /><Line yAxisId="accuracy" type="monotone" dataKey="accuracy" name="Accuracy %" stroke="var(--cyan)" strokeWidth={2} dot={false} /></LineChart></ResponsiveContainer></div><div className="chart-legend"><span><i className="lime" />WPM</span><span><i className="cyan" />Accuracy</span></div></article>
        <article className="panel chart-panel"><div className="panel-heading"><div><span>Active time</span><h2>Minutes of practice</h2></div></div><div className="chart-box tall"><ResponsiveContainer width="100%" height="100%"><BarChart data={chart} margin={{ top: 16, right: 8, left: -24, bottom: 0 }}><XAxis dataKey="label" axisLine={false} tickLine={false} tick={{ fill: 'var(--muted-text)', fontSize: 12 }} /><YAxis axisLine={false} tickLine={false} tick={{ fill: 'var(--muted-text)', fontSize: 12 }} /><Tooltip contentStyle={{ background: 'var(--surface-raised)', border: '1px solid var(--line)', borderRadius: 12 }} cursor={{ fill: 'var(--surface-raised)' }} /><Bar dataKey="minutes" name="Minutes" fill="var(--cyan)" radius={[5, 5, 0, 0]} maxBarSize={34} /></BarChart></ResponsiveContainer></div></article>
      </section>

      <section className="dashboard-grid lower-grid">
        <article className="panel"><div className="panel-heading"><div><span>Accuracy and response time</span><h2>Keys to practice</h2></div></div>{keys.length ? <div className="table-scroll"><table><thead><tr><th>Key</th><th>Attempts</th><th>Errors</th><th>Delay</th></tr></thead><tbody>{keys.map((item) => <tr key={item.key}><td><kbd className="table-key">{displayKey(item.key)}</kbd></td><td>{item.attempts}</td><td className={item.errorRate > 8 ? 'negative' : ''}>{item.errorRate}%</td><td>{item.latencyMs} ms</td></tr>)}</tbody></table></div> : <div className="empty-inline"><p>Complete a session to see statistics for each key.</p></div>}</article>
        <article className="panel"><div className="panel-heading"><div><span>Expected → pressed</span><h2>Frequently confused keys</h2></div></div>{confusions.length ? <div className="confusion-list">{confusions.map(([pair, count]) => { const [expected, actual] = pair.split('->'); return <div key={pair}><kbd>{displayKey(expected)}</kbd><ArrowDownRight size={16} /><kbd className="wrong">{displayKey(actual)}</kbd><span>{count} times</span></div> })}</div> : <div className="empty-inline"><p>No errors recorded for this period.</p></div>}</article>
      </section>

      <section className="panel export-panel"><div><span className="section-tag"><Braces size={15} />Data export</span><h2>Logs and analysis</h2><p>JSON includes all metrics and per-key statistics. Use CSV for spreadsheets.</p>{info?.logDirectory && <code className="log-path">{info.logDirectory}</code>}</div><div className="export-actions"><button className="button secondary" disabled={exporting} onClick={() => void doExport('json')}><FileJson size={17} />Export JSON</button><button className="button secondary" disabled={exporting} onClick={() => void doExport('csv')}><Download size={17} />Export CSV</button>{info?.isDesktop && <button className="button ghost" onClick={() => void openLogs()}><FolderOpen size={17} />Log folder</button>}</div></section>

      <section className="panel recent-panel"><div className="panel-heading"><div><span>Details</span><h2>Sessions in this period</h2></div></div>{recent.length ? <div className="table-scroll"><table><thead><tr><th>Mode</th><th>Date and time</th><th>Speed</th><th>Accuracy</th><th>Active</th><th>Errors</th><th>p95</th></tr></thead><tbody>{recent.map((session) => <tr key={session.id}><td><strong>{session.lessonTitle ?? sessionLabel(session.mode)}</strong><small className="table-subtitle">{sessionLabel(session.mode)}</small></td><td>{new Date(session.endedAt).toLocaleString('en-GB', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' })}</td><td><span className="metric-with-trend">{session.wpm}{session.wpm >= summary.wpm ? <ArrowUpRight size={14} className="positive" /> : <ArrowDownRight size={14} className="negative" />}</span></td><td>{session.accuracy}%</td><td>{Math.round(session.activeMs / 6000) / 10} min</td><td>{session.errors}</td><td>{session.p95LatencyMs} ms</td></tr>)}</tbody></table></div> : <div className="empty-state"><Activity size={28} /><h3>No sessions in this period</h3><p>Choose another period or start a new lesson.</p></div>}</section>
    </div>
  )
}
