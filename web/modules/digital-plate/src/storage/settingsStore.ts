import { DEFAULT_RETENTION_DAYS } from '@/lib/retention'
import type { Settings } from '@/types/nutrition'
import type { KV } from './kv'
import { settingsFieldSchemas } from './schema'

const SETTINGS_KEY = 'tarelka-settings'

/** WHO healthy diet: >= 400 g vegetables and fruit, ~25 g fibre, < 5 g salt, free sugars < 10 % of energy (~50 g at 2000 kcal). Water: EFSA 2.0-2.5 l. */
export const DEFAULT_SETTINGS: Settings = {
  photoRetentionDays: DEFAULT_RETENTION_DAYS,
  vegGoal: 400,
  fiberGoal: 25,
  saltMax: 5,
  sugarMax: 50,
  waterGoal: 2000,
  vegCountProduce: false,
}

type FieldKey = keyof typeof settingsFieldSchemas

/** Validates field by field; unknown keys are dropped, broken values fall back to defaults. Old {locale} files migrate as is. */
export const normalizeSettings = (value: unknown): { settings: Settings; fixed: FieldKey[] } => {
  const settings: Settings = { ...DEFAULT_SETTINGS }
  const fixed: FieldKey[] = []
  if (!value || typeof value !== 'object' || Array.isArray(value)) return { settings, fixed }
  const record = value as Record<string, unknown>
  for (const key of Object.keys(settingsFieldSchemas) as FieldKey[]) {
    if (!(key in record)) continue
    const parsed = settingsFieldSchemas[key].safeParse(record[key])
    if (parsed.success) (settings as Record<string, unknown>)[key] = parsed.data
    else fixed.push(key)
  }
  return { settings, fixed }
}

export const loadSettings = (kv: KV): { settings: Settings; fixed: FieldKey[] } => {
  const raw = kv.getItem(SETTINGS_KEY)
  if (!raw) return { settings: { ...DEFAULT_SETTINGS }, fixed: [] }
  try { return normalizeSettings(JSON.parse(raw)) } catch { return { settings: { ...DEFAULT_SETTINGS }, fixed: ['locale'] } }
}

export const saveSettings = (kv: KV, settings: Settings): boolean => {
  try { kv.setItem(SETTINGS_KEY, JSON.stringify(normalizeSettings(settings).settings)); return true } catch { return false }
}
