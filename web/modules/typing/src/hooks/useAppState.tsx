/* eslint-disable react-refresh/only-export-components */
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { AppState, LessonProgress, SessionResult, Settings } from '@/types'
import { achievements, type AchievementDefinition } from '@/data/achievements'
import { lessons } from '@/data/lessons'
import { appendSessionLog, defaultState, loadState, saveState } from '@/lib/storage'
import { clearStoredData } from '@/lib/clearData'

interface AppStateContextValue {
  state: AppState
  loading: boolean
  recordSession: (session: SessionResult) => Promise<AchievementDefinition[]>
  updateSettings: (settings: Partial<Settings>) => Promise<void>
  resetProgress: () => Promise<void>
}

const AppStateContext = createContext<AppStateContextValue | null>(null)

export function AppStateProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState<AppState>(defaultState)
  const [loading, setLoading] = useState(true)
  const stateRef = useRef(state)
  useEffect(() => { stateRef.current = state }, [state])

  useEffect(() => {
    let active = true
    loadState().then((loaded) => {
      if (active) {
        setState(loaded)
        setLoading(false)
      }
    })
    return () => { active = false }
  }, [])

  const commit = useCallback(async (next: AppState) => {
    stateRef.current = next
    setState(next)
    await saveState(next)
  }, [])

  const recordSession = useCallback(async (session: SessionResult) => {
    const current = stateRef.current
    const next: AppState = { ...current, sessions: [...current.sessions, session], lessonProgress: { ...current.lessonProgress }, achievements: { ...current.achievements } }
    if (session.lessonId) {
      const previous = current.lessonProgress[session.lessonId] ?? { attempts: 0, completed: false, bestWpm: 0, bestAccuracy: 0 }
      const lesson = lessons.find((item) => item.id === session.lessonId)
      const passed = lesson ? session.accuracy >= lesson.minAccuracy && session.wpm >= lesson.targetWpm : false
      const progress: LessonProgress = {
        attempts: previous.attempts + 1,
        completed: previous.completed || passed,
        bestWpm: Math.max(previous.bestWpm, session.wpm),
        bestAccuracy: Math.max(previous.bestAccuracy, session.accuracy),
        lastAt: session.endedAt,
      }
      next.lessonProgress[session.lessonId] = progress
    }
    const unlocked: AchievementDefinition[] = []
    achievements.forEach((achievement) => {
      if (!next.achievements[achievement.id] && achievement.value(next) >= achievement.target) {
        next.achievements[achievement.id] = session.endedAt
        unlocked.push(achievement)
      }
    })
    await appendSessionLog(session)
    await commit(next)
    return unlocked
  }, [commit])

  const updateSettings = useCallback(async (settings: Partial<Settings>) => {
    await commit({ ...stateRef.current, settings: { ...stateRef.current.settings, ...settings } })
  }, [commit])

  const resetProgress = useCallback(async () => {
    const settings = stateRef.current.settings
    await clearStoredData()
    await commit({ ...defaultState(), settings })
  }, [commit])

  const value = useMemo(() => ({ state, loading, recordSession, updateSettings, resetProgress }), [state, loading, recordSession, updateSettings, resetProgress])
  return <AppStateContext.Provider value={value}>{children}</AppStateContext.Provider>
}

export function useAppState() {
  const value = useContext(AppStateContext)
  if (!value) throw new Error('useAppState must be used inside AppStateProvider')
  return value
}
