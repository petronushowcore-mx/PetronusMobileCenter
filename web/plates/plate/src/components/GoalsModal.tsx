import { useState } from 'react'
import { Check } from 'lucide-react'
import { goalsError, isFullShare } from '@/lib/validation'
import type { Goals } from '@/types/nutrition'
import Modal from './Modal'

export default function GoalsModal({ goals, onSave, onClose }: { goals: Goals; onSave: (goals: Goals) => Promise<void>; onClose: () => void }) {
  const [draft, setDraft] = useState({
    calories: String(goals.calories),
    proteinPercent: String(goals.proteinPercent),
    fatPercent: String(goals.fatPercent),
    carbsPercent: String(goals.carbsPercent),
  })
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const sum = Number(draft.proteinPercent) + Number(draft.fatPercent) + Number(draft.carbsPercent)

  const submit = async () => {
    if (pending) return
    if (Object.values(draft).some((value) => !value.trim())) {
      setError('Complete all four fields.')
      return
    }
    const next = {
      calories: Number(draft.calories),
      proteinPercent: Number(draft.proteinPercent),
      fatPercent: Number(draft.fatPercent),
      carbsPercent: Number(draft.carbsPercent),
    }
    const validationError = goalsError(next)
    if (validationError) {
      setError(validationError)
      return
    }
    setPending(true)
    try {
      await onSave(next)
      onClose()
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : 'Could not save your targets.')
    } finally {
      setPending(false)
    }
  }

  const update = (key: keyof Goals, value: string) => setDraft((current) => ({ ...current, [key]: value }))

  return (
    <Modal title="Daily targets" description="These personal targets are for information only" onClose={onClose}>
      <div className="goals-form">
        <label className="field-group"><span>Energy, kcal</span><input className="text-input" type="number" min="800" max="10000" step="50" value={draft.calories} onChange={(event) => update('calories', event.target.value)} autoFocus /></label>
        <div className="goal-percent-grid">
          <label className="field-group"><span>Protein, %</span><input className="text-input" type="number" min="0" max="100" step="any" value={draft.proteinPercent} onChange={(event) => update('proteinPercent', event.target.value)} /></label>
          <label className="field-group"><span>Fat, %</span><input className="text-input" type="number" min="0" max="100" step="any" value={draft.fatPercent} onChange={(event) => update('fatPercent', event.target.value)} /></label>
          <label className="field-group"><span>Carbohydrates, %</span><input className="text-input" type="number" min="0" max="100" step="any" value={draft.carbsPercent} onChange={(event) => update('carbsPercent', event.target.value)} /></label>
        </div>
        <div className={`goal-sum ${isFullShare(sum) ? 'valid' : ''}`}><span>Total macros</span><strong>{Number(sum.toFixed(8))}%</strong></div>
        <p className="form-hint">The default split is 20 / 30 / 50% of energy. Ask a professional about your individual needs.</p>
        {error && <p className="form-error" role="alert">{error}</p>}
        <button className="button button-primary button-full" disabled={pending} onClick={submit}><Check size={18} /> Save targets</button>
      </div>
    </Modal>
  )
}
