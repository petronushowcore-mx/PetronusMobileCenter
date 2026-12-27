import { LockKeyhole, Medal } from 'lucide-react'
import { achievements } from '@/data/achievements'
import { useAppState } from '@/hooks/useAppState'

export default function Achievements() {
  const { state } = useAppState()
  const unlocked = Object.keys(state.achievements).length
  return (
    <div className="page achievements-page">
      <header className="page-header"><div><span className="section-tag">Milestones</span><h1>Achievements</h1><p>Earn awards for consistency, accuracy, streaks and speed.</p></div><div className="achievement-total"><Medal size={24} /><strong>{unlocked}<span> / {achievements.length}</span></strong><small>unlocked</small></div></header>
      <div className="course-progress"><div><strong>{Math.round((unlocked / achievements.length) * 100)}%</strong><span>of the collection</span></div><div className="progress-track"><i style={{ width: `${(unlocked / achievements.length) * 100}%` }} /></div></div>
      <section className="achievement-grid">
        {achievements.map((achievement) => {
          const unlockedAt = state.achievements[achievement.id]
          const current = achievement.value(state)
          const percent = Math.min(100, Math.round((current / achievement.target) * 100))
          const Icon = achievement.icon
          return <article className={`achievement-card ${unlockedAt ? 'unlocked' : ''}`} key={achievement.id}><div className="achievement-icon">{unlockedAt ? <Icon size={28} /> : <LockKeyhole size={23} />}</div><div className="achievement-copy"><h2>{achievement.title}</h2><p>{achievement.description}</p><div className="progress-track"><i style={{ width: `${percent}%` }} /></div><span>{unlockedAt ? `Unlocked ${new Date(unlockedAt).toLocaleDateString('en-GB')}` : `${Math.min(achievement.target, Math.round(current * 10) / 10)} / ${achievement.target} ${achievement.unit}`}</span></div></article>
        })}
      </section>
    </div>
  )
}
