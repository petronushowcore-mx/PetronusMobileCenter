import { localDateKey } from './nutrition'

export function localClock(date = new Date()): string {
  const hour = String(date.getHours()).padStart(2, '0')
  const minute = String(date.getMinutes()).padStart(2, '0')
  return hour + ':' + minute
}

export function recordedClock(at: string, offsetMinutes: number): string {
  return new Date(Date.parse(at) + offsetMinutes * 60_000).toISOString().slice(11, 16)
}

export function intakeTime(day: string, time: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day) || !/^\d{2}:\d{2}$/.test(time)) return null
  const value = new Date(day + 'T' + time)
  if (!Number.isFinite(value.getTime()) || localDateKey(value) !== day || localClock(value) !== time) return null
  return { consumedAt: value.toISOString(), utcOffsetMinutes: -value.getTimezoneOffset() }
}
