import { createContext, useContext } from 'react'
import type { Locale } from '@/types/nutrition'
import { formatAmount, formatDayTitle, formatTime, translate, type MessageKey, type Params } from './core'

export type I18n = {
  locale: Locale
  t: (key: MessageKey, params?: Params) => string
  amount: (value: number) => string
  day: (dateKey: string) => string
  time: (iso: string) => string
}

export const makeI18n = (locale: Locale): I18n => ({
  locale,
  t: (key, params) => translate(locale, key, params),
  amount: (value) => formatAmount(locale, value),
  day: (dateKey) => formatDayTitle(locale, dateKey),
  time: (iso) => formatTime(locale, iso),
})

export const I18nContext = createContext<I18n>(makeI18n('en'))
export const useI18n = () => useContext(I18nContext)
