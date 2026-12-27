import { ArrowRight, Crosshair, Gauge, Orbit, Shield, Timer, Zap } from 'lucide-react'
import { Link } from 'react-router'
import { useAppState } from '@/hooks/useAppState'
import { arcadeWords } from '@/data/lessons'

export default function Arcade() {
  const { state } = useAppState()
  const layout = state.settings.layout
  const best = (mode: 'orbit' | 'sprint') => state.sessions.filter((session) => session.mode === mode).reduce((value, session) => Math.max(value, session.score), 0)
  return (
    <div className="page arcade-page">
      <header className="page-header"><div><span className="section-tag">Games</span><h1>Arcade</h1><p>Test your typing accuracy as you race the clock or defend your station.</p></div></header>
      <section className="arcade-grid">
        <article className="arcade-card orbit-card">
          <div className="arcade-visual" aria-hidden="true"><span className="planet" /><span className="orbit-line" />{arcadeWords[layout].slice(0, 4).map((word, index) => <kbd key={word} style={{ '--i': index } as React.CSSProperties}>{word}</kbd>)}<Orbit size={42} /></div>
          <div className="arcade-copy"><span className="game-label"><Shield size={15} />Strategy + typing</span><h2>Orbit</h2><p>Type incoming words before they hit the station. They appear more often as you play.</p><ul><li><Crosshair size={15} />3 lives</li><li><Gauge size={15} />Combos for consecutive words</li><li><Timer size={15} />60 seconds</li></ul><div className="arcade-footer"><span>Best score <strong>{best('orbit')}</strong></span><Link className="button primary" to="/arcade/orbit">Play <ArrowRight size={18} /></Link></div></div>
        </article>
        <article className="arcade-card sprint-card">
          <div className="arcade-visual" aria-hidden="true"><Zap size={48} /><div className="speed-lines"><i /><i /><i /><i /></div><div className="sprint-words">{arcadeWords[layout].slice(5, 9).map((word) => <kbd key={word}>{word}</kbd>)}</div></div>
          <div className="arcade-copy"><span className="game-label"><Timer size={15} />Speed + endurance</span><h2>Sprint 60</h2><p>Type as many words as you can in one minute. Press Space to submit each word. A streak of correct words multiplies your score.</p><ul><li><Crosshair size={15} />Instant feedback</li><li><Gauge size={15} />Continuous play</li><li><Timer size={15} />60 seconds</li></ul><div className="arcade-footer"><span>Best score <strong>{best('sprint')}</strong></span><Link className="button primary" to="/arcade/sprint">Play <ArrowRight size={18} /></Link></div></div>
        </article>
      </section>
      <p className="arcade-note">Your practice history includes game speed, accuracy, active time, streaks and mistakes by key.</p>
    </div>
  )
}
