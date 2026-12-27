import { Award, CalendarDays, Crosshair, Flame, Gauge, Medal, Orbit, Sparkles, Timer, Trophy } from 'lucide-react'
import type { AppState, SessionResult } from '@/types'
import { aggregate, practiceDayStreak } from '@/lib/analytics'

export interface AchievementDefinition {
  id: string
  title: string
  description: string
  icon: typeof Award
  target: number
  unit: string
  value: (state: AppState) => number
}

const max = (sessions: SessionResult[], selector: (session: SessionResult) => number) => sessions.reduce((value, session) => Math.max(value, selector(session)), 0)

export const achievements: AchievementDefinition[] = [
  { id: 'first', title: 'First steps', description: 'Finish your first session', icon: Sparkles, target: 1, unit: 'session', value: (state) => state.sessions.length },
  { id: 'ten-sessions', title: 'In rhythm', description: 'Finish 10 sessions', icon: CalendarDays, target: 10, unit: 'sessions', value: (state) => state.sessions.length },
  { id: 'thousand', title: 'A thousand characters', description: 'Type 1,000 characters correctly', icon: Medal, target: 1000, unit: 'characters', value: (state) => aggregate(state.sessions).correct },
  { id: 'hour', title: 'An hour of practice', description: 'Log 60 minutes of active typing', icon: Timer, target: 60, unit: 'minutes', value: (state) => Math.floor(aggregate(state.sessions).activeMs / 60000) },
  { id: 'streak-50', title: 'Steady hands', description: 'Type 50 characters in a row without an error', icon: Flame, target: 50, unit: 'characters', value: (state) => max(state.sessions, (session) => session.bestStreak) },
  { id: 'streak-150', title: 'Autopilot', description: 'Type 150 characters in a row without an error', icon: Crosshair, target: 150, unit: 'characters', value: (state) => max(state.sessions, (session) => session.bestStreak) },
  { id: 'accurate', title: 'Almost perfect', description: 'Reach 98% accuracy over at least 80 characters', icon: Crosshair, target: 98, unit: '% accuracy', value: (state) => max(state.sessions.filter((session) => session.correctChars >= 80), (session) => session.accuracy) },
  { id: 'speed-40', title: 'Steady pace', description: 'Reach 40 words per minute', icon: Gauge, target: 40, unit: 'wpm', value: (state) => max(state.sessions, (session) => session.wpm) },
  { id: 'speed-60', title: 'Quick fingers', description: 'Reach 60 words per minute', icon: Trophy, target: 60, unit: 'wpm', value: (state) => max(state.sessions, (session) => session.wpm) },
  { id: 'seven-days', title: 'A week at the keyboard', description: 'Practice for 7 days in a row', icon: CalendarDays, target: 7, unit: 'days', value: (state) => practiceDayStreak(state.sessions) },
  { id: 'orbit-1000', title: 'Orbit defender', description: 'Score 1,000 points in Orbit', icon: Orbit, target: 1000, unit: 'points', value: (state) => max(state.sessions.filter((session) => session.mode === 'orbit'), (session) => session.score) },
  { id: 'lessons-6', title: 'Halfway there', description: 'Complete 6 different lessons', icon: Award, target: 6, unit: 'lessons', value: (state) => Object.values(state.lessonProgress).filter((lesson) => lesson.completed).length },
]
