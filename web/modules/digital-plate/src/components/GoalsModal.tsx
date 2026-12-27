import { useState } from 'react'
import { Check } from 'lucide-react'
import { useI18n } from '@/i18n/context'
import type { Goals } from '@/types/nutrition'
import Modal from './Modal'

export default function GoalsModal({ goals, onSave, onClose }: { goals: Goals; onSave: (goals: Goals) => void; onClose: () => void }) {
  const { t } = useI18n()
  const [draft, setDraft] = useState<Record<keyof Goals, string>>({
    calories: String(goals.calories), proteinPercent: String(goals.proteinPercent), fatPercent: String(goals.fatPercent), carbsPercent: String(goals.carbsPercent),
  })
  const [error, setError] = useState('')
  const value = (key: keyof Goals) => (/^\d{1,5}$/.test(draft[key]) ? Number(draft[key]) : NaN)
  const sum = value('proteinPercent') + value('fatPercent') + value('carbsPercent')

  const submit = () => {
    const calories = value('calories')
    if (!(calories >= 800 && calories <= 10000)) { setError(t('goals.errorCalories')); return }
    if (!Number.isFinite(sum) || sum !== 100) { setError(t('goals.errorSum', { sum: Number.isFinite(sum) ? sum : '?' })); return }
    onSave({ calories, proteinPercent: value('proteinPercent'), fatPercent: value('fatPercent'), carbsPercent: value('carbsPercent') })
    onClose()
  }

  const field = (key: keyof Goals, label: string) => (
    <label className="field-group"><span>{label}</span><input className="text-input" inputMode="numeric" maxLength={5} value={draft[key]} onChange={(event) => setDraft({ ...draft, [key]: event.target.value.replace(/[^\d]/g, '') })} data-autofocus={key === 'calories' ? true : undefined} /></label>
  )

  return (
    <Modal title={t('goals.title')} description={t('goals.description')} onClose={onClose}>
      <div className="goals-form">
        {field('calories', t('goals.calories'))}
        <div className="goal-percent-grid">
          {field('proteinPercent', t('goals.protein'))}
          {field('fatPercent', t('goals.fat'))}
          {field('carbsPercent', t('goals.carbs'))}
        </div>
        <div className={`goal-sum ${sum === 100 ? 'valid' : ''}`}><span>{t('goals.sum')}</span><strong>{Number.isFinite(sum) ? sum : '?'}%</strong></div>
        <p className="form-hint">{t('goals.hint')}</p>
        {error && <p className="form-error" role="alert">{error}</p>}
        <button className="button button-primary button-full" onClick={submit}><Check size={18} /> {t('goals.save')}</button>
      </div>
    </Modal>
  )
}
