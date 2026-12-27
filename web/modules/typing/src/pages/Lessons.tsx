import { ArrowRight, BrainCircuit, Check, LockKeyhole, Target } from 'lucide-react'
import { Link } from 'react-router'
import { useAppState } from '@/hooks/useAppState'
import { isUnlocked, lessonsFor } from '@/data/lessons'

export default function Lessons() {
  const { state } = useAppState()
  const layout = state.settings.layout
  const values = lessonsFor(layout)
  const completed = values.filter((lesson) => state.lessonProgress[lesson.id]?.completed).length
  return (
    <div className="page lessons-page">
      <header className="page-header">
        <div><span className="section-tag">Step-by-step course</span><h1>From the home row to touch typing</h1><p>Reach the target speed with at least 94% accuracy to unlock the next lesson.</p></div>
      </header>

      <Link to="/practice/adaptive" className="adaptive-banner">
        <span className="adaptive-icon"><BrainCircuit size={28} /></span>
        <div><span>Personalised drills</span><h2>Adaptive practice</h2><p>Practice the keys you miss or press slowly. The text gets harder as you improve.</p></div>
        <span className="button primary">Generate text <ArrowRight size={18} /></span>
      </Link>

      <div className="course-progress"><div><strong>{completed} of {values.length}</strong><span>lessons complete</span></div><div className="progress-track"><i style={{ width: `${(completed / values.length) * 100}%` }} /></div></div>

      <section className="lesson-grid" aria-label="Lesson list">
        {values.map((lesson) => {
          const unlocked = isUnlocked(lesson, state)
          const progress = state.lessonProgress[lesson.id]
          const content = (
            <>
              <div className="lesson-card-top"><span className="lesson-index">{String(lesson.level).padStart(2, '0')}</span>{progress?.completed ? <span className="status success"><Check size={14} />Complete</span> : unlocked ? <span className="status">Available</span> : <LockKeyhole size={17} />}</div>
              <div className="lesson-card-copy"><span>{lesson.keys}</span><h2>{lesson.title}</h2><p>{lesson.subtitle}</p></div>
              <div className="lesson-card-footer"><span><Target size={15} />{lesson.targetWpm} wpm</span>{progress && <span>Best {progress.bestWpm}</span>}{unlocked && <ArrowRight size={18} />}</div>
            </>
          )
          return unlocked ? <Link to={`/practice/${lesson.id}`} className={`lesson-card ${progress?.completed ? 'completed' : ''}`} key={lesson.id}>{content}</Link> : <div className="lesson-card locked" aria-label={`${lesson.title} — locked`} key={lesson.id}>{content}</div>
        })}
      </section>
    </div>
  )
}
