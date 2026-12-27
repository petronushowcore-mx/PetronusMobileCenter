import { useState } from 'react'
import { Check, RotateCcw } from 'lucide-react'
import { useI18n } from '@/i18n/context'
import { RETENTION_OPTIONS } from '@/lib/retention'
import { DEFAULT_SETTINGS, normalizeSettings } from '@/storage/settingsStore'
import type { Settings } from '@/types/nutrition'
import Modal from './Modal'

type NumberKey = 'vegGoal' | 'fiberGoal' | 'saltMax' | 'sugarMax' | 'waterGoal'
const NUMBER_FIELDS: { key: NumberKey; unit: 'g' | 'ml'; decimal?: boolean }[] = [
  { key: 'vegGoal', unit: 'g' },
  { key: 'fiberGoal', unit: 'g' },
  { key: 'saltMax', unit: 'g', decimal: true },
  { key: 'sugarMax', unit: 'g' },
  { key: 'waterGoal', unit: 'ml' },
]

export default function SettingsModal({ settings, onSave, onClose }: { settings: Settings; onSave: (settings: Settings) => void; onClose: () => void }) {
  const { t } = useI18n()
  const [draft, setDraft] = useState<Record<NumberKey, string>>(() => Object.fromEntries(NUMBER_FIELDS.map(({ key }) => [key, String(settings[key])])) as Record<NumberKey, string>)
  const [retention, setRetention] = useState<string>(settings.photoRetentionDays === null ? 'never' : String(settings.photoRetentionDays))
  const [vegCountProduce, setVegCountProduce] = useState(settings.vegCountProduce)
  const [error, setError] = useState('')

  const submit = () => {
    const candidate: Record<string, unknown> = { ...settings, vegCountProduce, photoRetentionDays: retention === 'never' ? null : Number(retention) }
    for (const { key } of NUMBER_FIELDS) candidate[key] = Number(draft[key].replace(',', '.'))
    const { settings: next, fixed } = normalizeSettings(candidate)
    if (fixed.length || NUMBER_FIELDS.some(({ key }) => draft[key].trim() === '')) { setError(t('settings.error', { field: t(`settings.${fixed[0] ?? 'vegGoal'}` as const) })); return }
    onSave({ ...next, locale: settings.locale })
    onClose()
  }

  const resetWho = () => {
    setDraft(Object.fromEntries(NUMBER_FIELDS.map(({ key }) => [key, String(DEFAULT_SETTINGS[key])])) as Record<NumberKey, string>)
    setVegCountProduce(DEFAULT_SETTINGS.vegCountProduce)
    setError('')
  }

  return (
    <Modal title={t('settings.title')} description={t('settings.description')} onClose={onClose}>
      <div className="settings-form">
        <fieldset>
          <legend>{t('settings.normsTitle')}</legend>
          <div className="settings-grid">
            {NUMBER_FIELDS.map(({ key, unit, decimal }) => (
              <label className="field-group" key={key}>
                <span>{t(`settings.${key}` as const)}, {t(unit === 'g' ? 'unit.g' : 'unit.ml')}</span>
                <input className="text-input" inputMode={decimal ? 'decimal' : 'numeric'} maxLength={5} value={draft[key]} data-field={key}
                  onChange={(event) => setDraft({ ...draft, [key]: event.target.value.replace(decimal ? /[^\d.,]/g : /[^\d]/g, '') })} />
              </label>
            ))}
          </div>
          <label className="check-row"><input type="checkbox" checked={vegCountProduce} onChange={(event) => setVegCountProduce(event.target.checked)} /> <span>{t('settings.vegCountProduce')}</span></label>
          <p className="form-hint">{t('settings.normsHint')}</p>
          <button type="button" className="link-button" onClick={resetWho}><RotateCcw size={15} /> {t('settings.resetWho')}</button>
        </fieldset>
        <fieldset>
          <legend>{t('settings.photosTitle')}</legend>
          <label className="field-group"><span>{t('settings.retention')}</span>
            <select className="text-input" value={retention} onChange={(event) => setRetention(event.target.value)} data-field="retention">
              {RETENTION_OPTIONS.map((days) => <option key={String(days)} value={days === null ? 'never' : String(days)}>{days === null ? t('settings.retentionNever') : t('settings.retentionDays', { count: days })}</option>)}
            </select>
          </label>
          <p className="form-hint">{t('settings.retentionHint')}</p>
        </fieldset>
        {error && <p className="form-error" role="alert">{error}</p>}
        <button className="button button-primary button-full" onClick={submit}><Check size={18} /> {t('settings.save')}</button>
      </div>
    </Modal>
  )
}
