import type { Locale } from '@/types/nutrition'
import { en, type Dict } from './en'

export const DICTS: Record<Locale, Dict> = { en }
export type MessageKey = keyof Dict
export type Params = Record<string, string | number>

const pluralRules: Partial<Record<Locale, Intl.PluralRules>> = {}

/** Plural forms are written as "one|other". */
const pickPlural = (locale: Locale, text: string, count: number) => {
  if (!text.includes('|')) return text
  const forms = text.split('|')
  const rules = pluralRules[locale] ?? (pluralRules[locale] = new Intl.PluralRules(locale))
  const category = rules.select(count)
  const order = ['one', 'other']
  const index = order.indexOf(category)
  return forms[index >= 0 && index < forms.length ? index : forms.length - 1]
}

export const translate = (locale: Locale, key: MessageKey, params?: Params): string => {
  const raw = DICTS[locale][key] ?? key
  const text = params && typeof params.count === 'number' ? pickPlural(locale, raw, params.count) : raw
  return params ? text.replace(/\{(\w+)\}/g, (match, name: string) => (name in params ? String(params[name]) : match)) : text
}

export const detectLocale = (candidates: readonly (string | undefined)[]): Locale => {
  for (const candidate of candidates) {
    const base = candidate?.toLowerCase().split(/[-_]/)[0]
    if (base === 'en') return base
  }
  return 'en'
}

export const intlLocale = (_locale: Locale) => 'en-GB'

export const formatDayTitle = (locale: Locale, dateKey: string) => {
  const text = new Intl.DateTimeFormat(intlLocale(locale), { weekday: 'long', day: 'numeric', month: 'long' }).format(new Date(`${dateKey}T12:00:00`))
  return text.charAt(0).toLocaleUpperCase(intlLocale(locale)) + text.slice(1)
}

export const formatTime = (locale: Locale, iso: string) => {
  const date = new Date(iso)
  return Number.isNaN(date.getTime()) ? '' : date.toLocaleTimeString(intlLocale(locale), { hour: '2-digit', minute: '2-digit' })
}

export const formatAmount = (locale: Locale, value: number) => new Intl.NumberFormat(intlLocale(locale), { maximumFractionDigits: value >= 100 ? 0 : 1 }).format(value)
