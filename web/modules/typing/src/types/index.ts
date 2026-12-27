export type Layout = 'en'
export type SessionMode = 'lesson' | 'adaptive' | 'orbit' | 'sprint'
export type Page = 'home' | 'lessons' | 'arcade' | 'stats' | 'achievements' | 'settings'

export interface Lesson {
  id: string
  layout: Layout
  level: number
  title: string
  subtitle: string
  keys: string
  targetWpm: number
  minAccuracy: number
  words: string[]
  patterns?: string[]
}

export interface KeyMetric {
  attempts: number
  errors: number
  latencyMs: number
  latencySamples: number
}

export interface SessionSample {
  atMs: number
  correctChars: number
  errors: number
  activeMs: number
}

export interface SessionResult {
  schemaVersion: 1
  id: string
  startedAt: string
  endedAt: string
  mode: SessionMode
  layout: Layout
  lessonId?: string
  lessonTitle?: string
  level: number
  activeMs: number
  wallMs: number
  totalKeys: number
  correctChars: number
  errors: number
  backspaces: number
  bestStreak: number
  cpm: number
  wpm: number
  accuracy: number
  meanLatencyMs: number
  p95LatencyMs: number
  score: number
  keyStats: Record<string, KeyMetric>
  confusions: Record<string, number>
  samples: SessionSample[]
}

export interface LessonProgress {
  attempts: number
  completed: boolean
  bestWpm: number
  bestAccuracy: number
  lastAt?: string
}

export interface Settings {
  layout: Layout
  sound: boolean
  showKeyboard: boolean
  lessonLength: 'short' | 'normal' | 'long'
}

export interface AppState {
  version: 1
  profileId: string
  createdAt: string
  sessions: SessionResult[]
  lessonProgress: Record<string, LessonProgress>
  achievements: Record<string, string>
  settings: Settings
}

export interface LogEvent {
  schema: 'klavish.event.v1'
  type: 'session_completed'
  recordedAt: string
  appVersion: string
  data: SessionResult
}

export interface DesktopInfo {
  isDesktop: boolean
  platform: string
  arch: string
  version: string
  logDirectory?: string
}

export interface DesktopBridge {
  load: () => Promise<AppState | null>
  save: (state: AppState) => Promise<void>
  appendSession: (session: SessionResult) => Promise<void>
  exportData: (format: 'json' | 'csv', content: string) => Promise<string | null>
  openLogs: () => Promise<string | null>
  clearData: () => Promise<void>
  getInfo: () => Promise<DesktopInfo>
}

declare global {
  interface Window {
    klavish?: DesktopBridge
  }
}
