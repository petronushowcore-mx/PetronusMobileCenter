import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { BarChart3, BookOpen, CalendarDays, Camera, Check, Leaf, Trash2, TriangleAlert, X } from 'lucide-react'
import AddFoodModal, { type AddTab, type CustomPrefill, type SaveMineInput } from '@/components/AddFoodModal'
import AnalysisView from '@/components/AnalysisView'
import DiaryView from '@/components/DiaryView'
import EatingJournalPanel from '@/components/EatingJournalPanel'
import ErrorBoundary from '@/components/ErrorBoundary'
import FeedbackControl from '@/components/FeedbackControl'
import GoalsModal from '@/components/GoalsModal'
import GuideView from '@/components/GuideView'
import Modal from '@/components/Modal'
import SettingsModal from '@/components/SettingsModal'
import StatsView from '@/components/StatsView'
import { DISHES, isDishCode } from '@/data/foods'
import { dishName } from '@/data/localize'
import { I18nContext, makeI18n } from '@/i18n/context'
import { type MessageKey, type Params } from '@/i18n/core'
import { preparePhoto, thumbFromDataUrl } from '@/lib/image'
import { dayTotals } from '@/lib/daily'
import {
  EATING_JOURNAL_KEY, hungerMinutesForSignal, loadEatingJournal, mergeEatingJournal, recordMeasurement, recordSignal,
  saveEatingJournal, setEatingSettings, startFast, stopFast, summarizeHunger, type EatingJournal,
} from '@/lib/eatingJournal'
import { connectJournalObservations } from '@/lib/journalObservations'
import { intakeTime, localClock, recordedClock } from '@/lib/intakeTime'
import { planPhotoCleanup } from '@/lib/retention'
import { nutritionSourceOf } from '@/lib/source'
import { withCount, withGrams, withUnit } from '@/lib/units'
import { defaultMealType, dishItems, localDateKey, newId, replaceDishItems, rescaleItems } from '@/lib/nutrition'
import { MAX_UNAVAILABLE_ATTEMPTS, dishFromRecognition, failedAttempt, isAccepted, itemsFromRecognition, mergeQueueRun, processQueue, reviveUnavailable } from '@/queue/processQueue'
import { PROVIDER_READY_EVENT, THEME_EVENT, parseTheme, resolveConfig, type TarelkaConfig } from '@/recognition/config'
import type { MealCorrectionPreview } from '@/recognition/mealCorrections'
import { errorCode, isPaidAttempt, isUnavailable, type RecognitionAlternative, type RecognitionResult, type RecognizerUnavailableError } from '@/recognition/types'
import { loadBodyLog, saveBodyLog, saveWaterIntake, setWeight, waterForDay, WaterIntakeConflictError } from '@/storage/bodyStore'
import { KEYS, commitDiary, loadGoals, localDiaryBackend, openDiary, parseDiaryValue, saveGoals, type DiaryBackend, type LoadNotice } from '@/storage/diaryStore'
import { MAX_IMPORT_MB, buildExport, isImportTooLarge, mergeBody, mergeMeals, mergeMyProducts, parseImport, photosToRestore } from '@/storage/exportImport'
import { checkStorageHigh, requestPersistentStorage } from '@/storage/quota'
import { loadMyProducts, removeMyProduct, saveMyProducts, touchMyProduct, upsertMyProduct } from '@/storage/myProducts'
import { loadSettings, saveSettings } from '@/storage/settingsStore'
import { applyTheme, resolveTheme } from '@/theme'
import { browserKV } from '@/storage/kv'
import { applyLegacyMoves, type MigratedMeal } from '@/storage/migrate'
import { createPhotoStore } from '@/storage/photoStore'
import type { AnalysisError, Draft } from '@/types/draft'
import type { BodyLog, Goals, Locale, Meal, MealItem, MyProduct, Settings, Theme, Unit, WaterIntake } from '@/types/nutrition'
import './App.css'
import './tarelka.css'
import './dashboard.css'
import './text-wrap.css'

type View = 'analysis' | 'diary' | 'stats' | 'guide'
type Toast = { id: number; key: MessageKey; params?: Params; tone: 'ok' | 'warn' }

const QUEUE_INTERVAL_MS = 60_000
const CHANNEL = 'tarelka'
type MealsChange = (meals: MigratedMeal[]) => MigratedMeal[] | null
const KNOWN_DISHES = Object.keys(DISHES).filter((code) => code !== 'manual_meal')

const emptyDraft = (): Draft => ({
  mealId: null, photo: null, thumb: null, photoId: null, dishCode: null, items: [], portion: 1,
  mealType: defaultMealType(), date: localDateKey(), consumedTime: localClock(), review: null, alternatives: [],
})

function draftIntake(draft: Draft) {
  if (!draft.consumedTime) return null
  const original = draft.recordedIntake
  if (original && original.date === draft.date && recordedClock(original.consumedAt, original.utcOffsetMinutes) === draft.consumedTime) return original
  return intakeTime(draft.date, draft.consumedTime)
}

export default function App() {
  const [kv] = useState(browserKV)
  const [photos] = useState(createPhotoStore)
  const [config, setConfig] = useState<TarelkaConfig>(() => resolveConfig())
  const configRef = useRef(config)
  const [initialGoals] = useState(() => loadGoals(kv))
  const [settings, setSettings] = useState<Settings>(() => loadSettings(kv).settings)
  const [body, setBody] = useState<BodyLog>(() => loadBodyLog(kv))
  const [eatingJournal, setEatingJournal] = useState(() => loadEatingJournal(kv))
  const journalOffers = useRef<ReturnType<typeof connectJournalObservations> | null>(null)
  const [myProducts, setMyProducts] = useState<MyProduct[]>(() => loadMyProducts(kv))
  const myProductsRef = useRef(myProducts)
  const [settingsOpen, setSettingsOpen] = useState(false)
  const [scanning, setScanning] = useState(false)
  const [theme, setTheme] = useState<Theme>(config.theme)
  const locale: Locale = 'en'
  const i18n = useMemo(() => makeI18n(locale), [locale])
  const { t } = i18n
  const dictateMeal = config.dictateMeal

  const [view, setView] = useState<View>('analysis')
  const [meals, setMeals] = useState<MigratedMeal[]>([])
  const mealsRef = useRef(meals)
  const [ready, setReady] = useState(false)
  const readyRef = useRef(false)
  const [readOnly, setReadOnly] = useState(false)
  const readOnlyRef = useRef(false)
  const [legacyPending, setLegacyPending] = useState(false)
  const diaryRef = useRef<{ backend: DiaryBackend; rev?: string } | null>(null)
  const loadRef = useRef<Promise<void> | null>(null)
  const chainRef = useRef<Promise<unknown>>(Promise.resolve())
  const channelRef = useRef<BroadcastChannel | null>(null)
  const [goals, setGoals] = useState<Goals>(initialGoals.goals)
  const [notices, setNotices] = useState<LoadNotice[]>(initialGoals.notice ? [initialGoals.notice] : [])
  const [draft, setDraft] = useState<Draft>(emptyDraft)
  const [correctionSession, setCorrectionSession] = useState(0)
  const reviewItems = useMemo(() => draft.review ? itemsFromRecognition(draft.review) : [], [draft.review])
  const [analyzing, setAnalyzing] = useState(false)
  const [error, setError] = useState<AnalysisError | null>(null)
  const [addModal, setAddModal] = useState<{ tab: AddTab; query: string; prefill?: CustomPrefill; key?: number } | null>(null)
  const [goalsOpen, setGoalsOpen] = useState(false)
  const [deleteCandidate, setDeleteCandidate] = useState<Meal | null>(null)
  const [diaryDate, setDiaryDate] = useState(localDateKey())
  const [toast, setToast] = useState<Toast | null>(null)
  const [online, setOnline] = useState(() => typeof navigator === 'undefined' || navigator.onLine !== false)
  const [syncing, setSyncing] = useState(false)
  const syncingRef = useRef(false)
  const abortRef = useRef<AbortController | null>(null)
  const photoLoadRef = useRef<AbortController | null>(null)
  const savingMealRef = useRef(false)
  const toastCounter = useRef(0)

  useEffect(() => { document.documentElement.lang = locale; document.title = t('app.title') }, [locale, t])

  useEffect(() => {
    const feed = connectJournalObservations(window, kv)
    journalOffers.current = feed
    return () => { journalOffers.current = null; feed.close() }
  }, [kv])

  // Theme: the host's choice wins; 'auto' follows prefers-color-scheme and reacts to system changes.
  useEffect(() => {
    const media = typeof window.matchMedia === 'function' ? window.matchMedia('(prefers-color-scheme: dark)') : null
    const apply = () => applyTheme(resolveTheme(theme, Boolean(media?.matches)))
    apply()
    media?.addEventListener?.('change', apply)
    return () => media?.removeEventListener?.('change', apply)
  }, [theme])
  useEffect(() => {
    const onTheme = (event: Event) => { const next = parseTheme((event as CustomEvent).detail); if (next) setTheme(next) }
    window.addEventListener(THEME_EVENT, onTheme)
    return () => window.removeEventListener(THEME_EVENT, onTheme)
  }, [])

  const notify = useCallback((key: MessageKey, params?: Params, tone: Toast['tone'] = 'ok') => {
    toastCounter.current += 1
    setToast({ id: toastCounter.current, key, params, tone })
  }, [])

  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(null), 4500)
    return () => window.clearTimeout(timer)
  }, [toast])

  const addNotice = useCallback((notice: LoadNotice) => setNotices((current) => (current.some((entry) => entry.kind === notice.kind) ? current : [...current, notice])), [])

  /**
   * The only way meals change. Writes are serialized; change() receives the current records (also when another tab wrote
   * meanwhile) and the state changes only after storage accepted the write: on failure nothing is shown as saved.
   * quiet: background jobs (retention, queue, migration) do not show the read-only toast.
   */
  const updateMeals = useCallback((change: MealsChange, quiet = false): Promise<boolean> => {
    const run = chainRef.current.then(async () => {
      await loadRef.current
      const diary = diaryRef.current
      if (!diary) return false
      if (readOnlyRef.current) { if (!quiet) notify('toast.readOnly', undefined, 'warn'); return false }
      const result = await commitDiary(diary.backend, { rev: diary.rev, meals: mealsRef.current }, change)
      if (!result.ok) {
        if (result.reason === 'failed') notify('toast.storageFull', undefined, 'warn')
        if (result.reason === 'photo_cleanup_failed') notify('toast.photoCleanupFailed', undefined, 'warn')
        if (result.reason === 'conflict' && !quiet) notify('toast.readOnly', undefined, 'warn')
        return false
      }
      if (diary.backend.kind === 'local') {
        // Local fallback may only release in-memory photos, after localStorage accepted the diary write.
        for (const id of result.removedPhotoIds) await photos.delete(id)
      }
      diary.rev = result.state.rev
      mealsRef.current = result.state.meals
      setMeals(result.state.meals)
      channelRef.current?.postMessage({ type: 'diary', rev: result.state.rev })
      return true
    })
    chainRef.current = run.catch(() => false)
    return run
  }, [notify, photos])

  const warnIfStorageHigh = useCallback(async () => { if (await checkStorageHigh()) addNotice({ kind: 'storage_high' }) }, [addNotice])

  // Open the diary (IndexedDB; the old localStorage diary is moved there once).
  useEffect(() => {
    let cancelled = false
    const load = (async () => {
      const loaded = await openDiary(kv).catch(() => null)
      if (cancelled) return
      const backend = loaded?.backend ?? localDiaryBackend(kv)
      diaryRef.current = { backend, rev: loaded?.rev }
      mealsRef.current = loaded?.meals ?? []
      readOnlyRef.current = loaded?.readOnly ?? false
      setMeals(mealsRef.current)
      setReadOnly(readOnlyRef.current)
      setLegacyPending(loaded?.legacyPending ?? false)
      if (loaded) setNotices((current) => [...current, ...loaded.notices.filter((notice) => notice.kind !== 'migrated' || (notice.count ?? 0) > 0)])
    })()
    loadRef.current = load
    void load.then(async () => {
      if (cancelled) return
      readyRef.current = true
      setReady(true)
      // Records upgraded while reading (new fields, renamed duplicates) are written back once.
      const parsed = diaryRef.current ? parseDiaryValue(await diaryRef.current.backend.read().catch(() => undefined)) : null
      if (parsed?.upgraded) await updateMeals((current) => current, true)
      void requestPersistentStorage()
      void warnIfStorageHigh()
    })
    return () => { cancelled = true }
  }, [kv, updateMeals, warnIfStorageHigh])

  // Other tabs/windows: the diary is re-read when another one wrote it; small settings follow localStorage.
  useEffect(() => {
    const reloadDiary = () => {
      chainRef.current = chainRef.current.then(async () => {
        const diary = diaryRef.current
        if (!diary) return
        const parsed = parseDiaryValue(await diary.backend.read().catch(() => undefined))
        if (parsed.corrupt || parsed.readOnly || !parsed.rev || parsed.rev === diary.rev) return
        diary.rev = parsed.rev
        mealsRef.current = parsed.meals
        setMeals(parsed.meals)
      }).catch(() => undefined)
    }
    const channel = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(CHANNEL)
    channelRef.current = channel
    if (channel) channel.onmessage = (event: MessageEvent) => { if ((event.data as { type?: string } | null)?.type === 'diary') reloadDiary() }
    const onStorage = (event: StorageEvent) => {
      if (event.key === KEYS.settings) setSettings(loadSettings(kv).settings)
      else if (event.key === KEYS.body) setBody(loadBodyLog(kv))
      else if (event.key === EATING_JOURNAL_KEY) {
        setEatingJournal(loadEatingJournal(kv))
        journalOffers.current?.changed()
      }
      else if (event.key === KEYS.myProducts) { myProductsRef.current = loadMyProducts(kv); setMyProducts(myProductsRef.current) }
      else if (event.key === KEYS.goals) setGoals(loadGoals(kv).goals)
      else if (event.key === KEYS.diary) reloadDiary()
    }
    window.addEventListener('storage', onStorage)
    return () => { channel?.close(); channelRef.current = null; window.removeEventListener('storage', onStorage) }
  }, [kv])

  // Photo retention: full photos older than the chosen period are removed, thumbnails stay.
  useEffect(() => {
    if (!ready) return
    let deleted: string[] = []
    void updateMeals((current) => {
      const plan = planPhotoCleanup(current, settings.photoRetentionDays)
      deleted = plan.deletePhotoIds
      return plan.deletePhotoIds.length ? plan.meals : null
    }, true).then((ok) => {
      if (!ok || !deleted.length) return
      notify('toast.photosPurged', { count: deleted.length })
    })
  }, [ready, settings.photoRetentionDays, updateMeals, notify])

  const commitSettings = useCallback((next: Settings) => {
    if (!saveSettings(kv, next)) { notify('toast.storageFull', undefined, 'warn'); return false }
    setSettings(next)
    return true
  }, [kv, notify])

  const commitBody = async (change: (current: BodyLog) => BodyLog, conflictKey: MessageKey = 'body.conflict') => {
    const commit = () => {
      const current = loadBodyLog(kv)
      try {
        const next = change(current)
        if (next !== current && !saveBodyLog(kv, next)) {
          notify('toast.storageFull', undefined, 'warn')
          return false
        }
        setBody(next)
        return true
      } catch (error) {
        if (!(error instanceof WaterIntakeConflictError)) throw error
        setBody(current)
        notify(conflictKey, undefined, 'warn')
        return false
      }
    }
    return navigator.locks ? navigator.locks.request(KEYS.body, commit) : commit()
  }

  const commitEatingJournal = async (
    change: (current: EatingJournal) => EatingJournal | null,
    conflictKey: MessageKey = 'journal.recordConflict',
  ) => {
    const commit = () => {
      if (readOnlyRef.current) return false
      const current = loadEatingJournal(kv)
      const next = change(current)
      if (!next) { notify(conflictKey, undefined, 'warn'); return false }
      if (next !== current) {
        if (!saveEatingJournal(kv, next)) {
          notify('toast.storageFull', undefined, 'warn')
          return false
        }
        journalOffers.current?.changed()
      }
      setEatingJournal(next)
      return true
    }
    return navigator.locks ? navigator.locks.request(EATING_JOURNAL_KEY, commit) : commit()
  }

  const addDrink = async (ml: number, time?: string) => {
    const now = new Date()
    const recorded = time
      ? intakeTime(diaryDate, time)
      : diaryDate === localDateKey(now) ? { consumedAt: now.toISOString(), utcOffsetMinutes: -now.getTimezoneOffset() } : null
    if (!recorded) { notify('body.invalidTime', undefined, 'warn'); return false }
    const entry = { ...recorded, ml, id: newId('water'), revision: 1 }
    return commitBody((current) => saveWaterIntake(current, entry))
  }

  const editDrink = async (entry: WaterIntake, ml: number, time: string) => {
    const recorded = recordedClock(entry.consumedAt, entry.utcOffsetMinutes) === time ? entry : intakeTime(diaryDate, time)
    if (!recorded) { notify('body.invalidTime', undefined, 'warn'); return false }
    return commitBody((current) => saveWaterIntake(current, {
      ...entry, consumedAt: recorded.consumedAt, utcOffsetMinutes: recorded.utcOffsetMinutes, ml, revision: entry.revision + 1,
    }))
  }

  const deleteDrink = (entry: WaterIntake) => {
    void commitBody((current) => saveWaterIntake(current, { ...entry, revision: entry.revision + 1, deleted: true }))
  }

  const commitMyProducts = (next: MyProduct[]) => {
    if (!saveMyProducts(kv, next)) { notify('toast.storageFull', undefined, 'warn'); return false }
    myProductsRef.current = next
    setMyProducts(next)
    return true
  }

  // v1 records: move the full photo to the device store and keep only a thumbnail in the diary.
  // Merged by id into the CURRENT diary, so a meal saved meanwhile is never overwritten by the migration snapshot.
  useEffect(() => {
    if (!ready || !legacyPending) return
    let cancelled = false
    ;(async () => {
      const moved = new Map<string, MigratedMeal>()
      for (const meal of mealsRef.current) {
        if (!meal.legacyImage) continue
        const { legacyImage, ...rest } = meal
        try {
          const thumb = await thumbFromDataUrl(legacyImage)
          await photos.put(meal.id, legacyImage)
          moved.set(meal.id, { ...rest, thumb, photoId: meal.id })
        } catch {
          moved.set(meal.id, rest)
        }
      }
      if (cancelled) return
      const ok = await updateMeals((current) => applyLegacyMoves(current, moved), true)
      if (ok) { kv.removeItem(KEYS.legacyMeals); setLegacyPending(false) }
    })()
    return () => { cancelled = true }
  }, [ready, legacyPending, photos, updateMeals, kv])

  /** Re-reads the host bridge (a late MCC bridge announces itself with 'tarelka:provider-ready'). */
  const refreshConfig = useCallback(() => {
    const next = resolveConfig()
    configRef.current = next
    setConfig(next)
    if (next.theme !== 'auto') setTheme(next.theme)
    return next
  }, [])

  /** force: manual "count now" / provider-ready - ignores the backoff wait and revives records that gave up on a dead provider. */
  const runQueue = useCallback(async (force = false) => {
    if (!readyRef.current || readOnlyRef.current || syncingRef.current) return
    if (force) await updateMeals((current) => { const next = reviveUnavailable(current); return next.some((meal, index) => meal !== current[index]) ? next : null }, true)
    if (!mealsRef.current.some((meal) => meal.status === 'pending')) return
    syncingRef.current = true
    setSyncing(true)
    try {
      const active = configRef.current
      const run = await processQueue(mealsRef.current, { recognizer: active.recognizer, photos, threshold: active.confidenceThreshold, locale, knownDishCodes: KNOWN_DISHES, force })
      if (!run.changed) return
      const ok = await updateMeals((current) => { const merged = mergeQueueRun(current, run); return merged.applied ? merged.meals : null }, true)
      if (ok && run.counted) notify('toast.queueDone', { count: run.counted })
    } finally {
      syncingRef.current = false
      setSyncing(false)
    }
  }, [photos, locale, updateMeals, notify])

  useEffect(() => { if (ready) void runQueue() }, [ready, runQueue])

  useEffect(() => {
    const goOnline = () => { setOnline(true); void runQueue() }
    const goOffline = () => setOnline(false)
    const visible = () => { if (document.visibilityState === 'visible') void runQueue() }
    const providerReady = () => { refreshConfig(); void runQueue(true) }
    window.addEventListener('online', goOnline)
    window.addEventListener('offline', goOffline)
    window.addEventListener(PROVIDER_READY_EVENT, providerReady)
    document.addEventListener('visibilitychange', visible)
    const timer = window.setInterval(() => void runQueue(), QUEUE_INTERVAL_MS)
    return () => {
      window.removeEventListener('online', goOnline)
      window.removeEventListener('offline', goOffline)
      window.removeEventListener(PROVIDER_READY_EVENT, providerReady)
      document.removeEventListener('visibilitychange', visible)
      window.clearInterval(timer)
    }
  }, [runQueue, refreshConfig])

  useEffect(() => () => {
    photoLoadRef.current?.abort()
    abortRef.current?.abort()
  }, [])

  const cancelAnalysis = useCallback(() => {
    abortRef.current?.abort()
    abortRef.current = null
    setAnalyzing(false)
  }, [])

  const resetDraft = useCallback(() => {
    photoLoadRef.current?.abort()
    photoLoadRef.current = null
    cancelAnalysis()
    setError(null)
    setCorrectionSession((session) => session + 1)
    setDraft(emptyDraft())
  }, [cancelAnalysis])

  const newAnalysis = () => {
    resetDraft()
    setView('analysis')
    window.scrollTo({ top: 0 })
  }

  const loadPhoto = async (input: Blob | ((signal: AbortSignal) => Promise<Blob | null>), sourceError: AnalysisError['key'] = 'photo') => {
    photoLoadRef.current?.abort()
    const load = new AbortController()
    photoLoadRef.current = load
    cancelAnalysis()
    let errorKey = sourceError
    try {
      const file = typeof input === 'function' ? await input(load.signal) : input
      if (load.signal.aborted || file === null) return
      setError(null)
      setCorrectionSession((session) => session + 1)
      errorKey = 'photo'
      const { photo, thumb } = await preparePhoto(file)
      if (load.signal.aborted) return
      setDraft((current) => current.mealId
        ? { ...current, photo, thumb, photoId: null, review: null }
        : { ...emptyDraft(), mealType: current.mealType, date: current.date, consumedTime: current.consumedTime, photo, thumb })
    } catch {
      if (!load.signal.aborted) setError({ key: errorKey })
    } finally {
      if (photoLoadRef.current === load) photoLoadRef.current = null
    }
  }

  const openHostPhoto = (capability: 'capturePhoto' | 'pickPhoto') => {
    const request = configRef.current[capability]
    if (request) void loadPhoto(request)
  }

  const loadSample = () => loadPhoto(async (signal) => {
    const response = await fetch('./sample-caesar.jpg', { signal })
    if (!response.ok) throw new Error(String(response.status))
    return response.blob()
  }, 'sample')

  const draftFromResult = (current: Draft, result: RecognitionResult, accepted: boolean): Draft => {
    const confidence = result.usesReferencePortions ? undefined : result.confidence
    if (!accepted) return { ...current, review: result, alternatives: result.alternatives, items: [], dishCode: null, confidence, provider: result.provider, unmatchedFoods: result.unmatchedFoods }
    return {
      ...current,
      ...dishFromRecognition(result),
      items: replaceDishItems(current.items.filter((item) => item.source === 'manual' || item.source === 'custom'), itemsFromRecognition(result)),
      portion: 1,
      confidence,
      provider: result.provider,
      unmatchedFoods: result.unmatchedFoods,
      review: null,
      alternatives: result.alternatives,
    }
  }

  const ensurePhotoStored = async (current: Draft): Promise<string | null> => {
    if (current.photoId) return current.photoId
    if (!current.photo) return null
    const id = newId('photo')
    await photos.put(id, current.photo)
    return id
  }

  /** The provider is unreachable: the meal waits in the queue. A call that may have been billed counts as attempt 1 with backoff. */
  const queueDraft = async (current: Draft, failure: RecognizerUnavailableError, signal: AbortSignal) => {
    let photoId: string | null
    try {
      photoId = await ensurePhotoStored(current)
    } catch {
      if (!signal.aborted) setError({ key: 'failed' })
      return
    }
    let queued: Meal | null = null as Meal | null
    const ok = await updateMeals((meals) => {
      if (signal.aborted) return null
      const existing = current.mealId ? meals.find((meal) => meal.id === current.mealId) : undefined
      const now = new Date()
      const recorded = draftIntake(current)
      const base: Meal = {
        id: existing?.id ?? newId('meal'),
        date: current.date,
        createdAt: existing?.createdAt ?? now.toISOString(),
        updatedAt: now.toISOString(),
        consumedAt: recorded?.consumedAt,
        consumedUtcOffsetMinutes: recorded?.utcOffsetMinutes,
        type: current.mealType,
        dishCode: 'manual_meal',
        items: [],
        thumb: current.thumb ?? existing?.thumb,
        photoId: photoId ?? undefined,
        status: 'pending',
        attempts: 0,
      }
      const meal = isPaidAttempt(failure) ? failedAttempt(base, 'unavailable', MAX_UNAVAILABLE_ATTEMPTS, now) : base
      queued = meal
      return existing ? meals.map((entry) => (entry.id === meal.id ? meal : entry)) : [...meals, meal]
    })
    if (!ok && photoId && photoId !== current.photoId) await photos.delete(photoId).catch(() => undefined)
    if (!ok || !queued || signal.aborted) return
    const meal: Meal = queued
    notify(failure.reason === 'offline' ? 'toast.queuedOffline' : 'toast.queuedNoProvider', undefined, 'warn')
    setDiaryDate(meal.date)
    setDraft(emptyDraft())
    setView('diary')
    window.scrollTo({ top: 0 })
  }

  const analyze = async () => {
    if (!draft.photo || abortRef.current || photoLoadRef.current) return
    const controller = new AbortController()
    abortRef.current = controller
    setAnalyzing(true)
    setError(null)
    const snapshot = draft
    // A bridge injected after the page loaded is picked up here too (not only on 'tarelka:provider-ready').
    const active = configRef.current.source === 'none' ? refreshConfig() : configRef.current
    try {
      const result = await active.recognizer.recognize({ image: snapshot.photo!, locale, knownDishCodes: KNOWN_DISHES }, controller.signal)
      if (controller.signal.aborted) return
      setDraft((current) => draftFromResult(current, result, isAccepted(result, active.confidenceThreshold)))
    } catch (failure) {
      if (controller.signal.aborted) return
      if (isUnavailable(failure)) await queueDraft(snapshot, failure, controller.signal)
      else {
        const detailKey = errorCode(failure)
        if (detailKey === 'not_food' || detailKey === 'unrecognized') setError({ key: detailKey })
        else {
          if (failure instanceof Error) console.warn('[plate] provider answer rejected:', failure.message)
          setError({ key: 'response', detailKey })
        }
      }
    } finally {
      if (abortRef.current === controller) {
        abortRef.current = null
        setAnalyzing(false)
      }
    }
  }

  const pickDish = (code: string) => {
    setDraft((current) => ({
      ...current,
      dishCode: code,
      dishLabel: undefined,
      items: replaceDishItems(current.items.filter((item) => item.source !== 'provider'), dishItems(code, current.portion)),
      review: null,
      confidence: undefined,
      provider: undefined,
      unmatchedFoods: undefined,
    }))
    setError(null)
  }

  const pickAlternative = (alternative: RecognitionAlternative) => {
    if (isDishCode(alternative.code)) pickDish(alternative.code)
    else setAddModal({ tab: 'dish', query: alternative.name })
  }

  const acceptReview = () => setDraft((current) => (current.review ? draftFromResult(current, current.review, true) : current))

  const applyMealCorrection = (preview: MealCorrectionPreview) => {
    if (photoLoadRef.current || abortRef.current || !preview.changes.length || preview.unresolved.length) return
    setDraft((current) => {
      if (current.review !== draft.review || current.items !== draft.items || current.unmatchedFoods !== draft.unmatchedFoods) return current
      const unmatchedFoods = current.unmatchedFoods?.filter((name) => !preview.removedPendingNames.includes(name))
      return {
        ...current,
        items: preview.items,
        dishCode: 'manual_meal',
        dishLabel: undefined,
        unmatchedFoods: unmatchedFoods?.length ? unmatchedFoods : undefined,
        portion: 1,
        confidence: undefined,
        review: null,
        alternatives: [],
        originalStatus: undefined,
      }
    })
    setError(null)
  }

  const openAdd = (tab: AddTab, query = '') => setAddModal({ tab, query })

  const addItem = (item: MealItem) => {
    setDraft((current) => ({ ...current, dishCode: current.dishCode ?? 'manual_meal', review: null, items: [...current.items, item] }))
    if (item.myProductId) commitMyProducts(touchMyProduct(myProductsRef.current, item.myProductId))
    notify('toast.itemAdded')
  }

  const saveMine = (input: SaveMineInput): MyProduct | null => {
    const { products, product } = upsertMyProduct(myProductsRef.current, input)
    return commitMyProducts(products) ? product : null
  }

  const removeMine = (id: string) => { if (commitMyProducts(removeMyProduct(myProductsRef.current, id))) notify('toast.mineRemoved') }

  /**
   * Barcode only through the host bridge; Tarelka makes no requests of its own. The answer is never added or saved by itself:
   * the form opens filled in, the user checks it, decides on "save to My products" and confirms.
   */
  const scanBarcode = async () => {
    const scanner = configRef.current.scanBarcode
    if (!scanner || scanning) return
    setScanning(true)
    try {
      const result = await scanner({ locale })
      if (!result) return
      setAddModal({ tab: 'custom', query: '', prefill: { name: result.name, barcode: result.barcode, nutrition: result.nutrition, portion: result.portion, implausible: result.implausible }, key: Date.now() })
    } catch (failure) {
      notify(isUnavailable(failure) ? (failure.reason === 'timeout' ? 'barcode.timeout' : 'barcode.unavailable') : 'barcode.failed', undefined, 'warn')
    } finally {
      setScanning(false)
    }
  }

  const changePortion = (portion: number) => setDraft((current) => ({ ...current, portion, items: rescaleItems(current.items, current.portion, portion) }))
  const changeWeight = (id: string, grams: number) => setDraft((current) => ({ ...current, items: current.items.map((item) => (item.id === id ? withGrams(item, grams) : item)) }))
  const changeUnit = (id: string, unit: Unit) => setDraft((current) => ({ ...current, items: current.items.map((item) => (item.id === id ? withUnit(item, unit) : item)) }))
  const changeCount = (id: string, count: number) => setDraft((current) => ({ ...current, items: current.items.map((item) => (item.id === id ? withCount(item, count) : item)) }))
  const removeItem = (id: string) => setDraft((current) => ({ ...current, items: current.items.filter((item) => item.id !== id) }))

  const saveMeal = async () => {
    const dishCode = draft.dishCode
    if (!draft.items.length || !dishCode || photoLoadRef.current || savingMealRef.current) return
    const recorded = draftIntake(draft)
    if (draft.consumedTime && !recorded) { notify('body.invalidTime', undefined, 'warn'); return }
    savingMealRef.current = true
    try {
      let newPhotoId: string | null = null
      if (!draft.photoId) {
        try { newPhotoId = await ensurePhotoStored(draft) } catch { newPhotoId = null }
      }
      let saved: Meal | null = null as Meal | null
      let wasEdit = false
      const ok = await updateMeals((current) => {
        const existing = draft.mealId ? current.find((meal) => meal.id === draft.mealId) : undefined
        const now = new Date().toISOString()
        const meal: Meal = {
          id: existing?.id ?? newId('meal'),
          date: draft.date,
          createdAt: existing?.createdAt ?? now,
          updatedAt: existing ? now : undefined,
          consumedAt: recorded?.consumedAt,
          consumedUtcOffsetMinutes: recorded?.utcOffsetMinutes,
          ownerConfirmedAt: now,
          type: draft.mealType,
          dishCode,
          dishLabel: dishCode === 'provider' ? draft.dishLabel : undefined,
          items: draft.items,
          thumb: draft.thumb ?? existing?.thumb,
          photoId: newPhotoId ?? existing?.photoId,
          photoPurgedAt: newPhotoId ? undefined : existing?.photoPurgedAt,
          confidence: draft.confidence,
          provider: draft.provider,
          unmatchedFoods: draft.unmatchedFoods,
          status: 'done',
          nutritionSource: nutritionSourceOf(draft.items),
        }
        saved = meal
        wasEdit = Boolean(existing)
        return existing ? current.map((entry) => (entry.id === meal.id ? meal : entry)) : [...current, meal]
      })
      if (!ok || !saved) return
      const meal: Meal = saved
      notify(wasEdit ? 'toast.changesSaved' : 'toast.mealSaved')
      void warnIfStorageHigh()
      setDiaryDate(meal.date)
      resetDraft()
      setView('diary')
      window.scrollTo({ top: 0 })
    } finally {
      savingMealRef.current = false
    }
  }

  const editMeal = async (meal: Meal) => {
    resetDraft()
    const load = new AbortController()
    photoLoadRef.current = load
    let photo: string | null = null
    if (meal.photoId) {
      try { photo = (await photos.get(meal.photoId)) ?? null } catch { /* the thumbnail stays available as a preview */ }
    }
    if (load.signal.aborted) return
    photoLoadRef.current = null
    setDraft({
      mealId: meal.id, photo, thumb: meal.thumb ?? null, photoId: meal.photoId ?? null,
      dishCode: meal.items.length ? meal.dishCode : null, dishLabel: meal.dishLabel, items: meal.items, portion: 1,
      mealType: meal.type, date: meal.date, createdAt: meal.createdAt, confidence: meal.confidence, provider: meal.provider,
      consumedTime: meal.consumedAt && meal.consumedUtcOffsetMinutes !== undefined
        ? recordedClock(meal.consumedAt, meal.consumedUtcOffsetMinutes) : undefined,
      recordedIntake: meal.consumedAt && meal.consumedUtcOffsetMinutes !== undefined
        ? { date: meal.date, consumedAt: meal.consumedAt, utcOffsetMinutes: meal.consumedUtcOffsetMinutes } : undefined,
      unmatchedFoods: meal.unmatchedFoods,
      review: null, alternatives: [], originalStatus: meal.status,
    })
    setView('analysis')
    window.scrollTo({ top: 0 })
  }

  const repeatMeal = (meal: Meal) => {
    if (readOnlyRef.current || meal.status !== 'done' || !meal.items.length) return
    resetDraft()
    setDraft({
      ...emptyDraft(),
      mealType: meal.type,
      dishCode: meal.dishCode,
      dishLabel: meal.dishLabel,
      items: meal.items.map((item) => ({ ...item, id: newId('item'), nutrition: { ...item.nutrition } })),
    })
    setView('analysis')
    window.scrollTo({ top: 0 })
  }

  const confirmDelete = async () => {
    if (!deleteCandidate) return
    if (!(await updateMeals((current) => current.filter((meal) => meal.id !== deleteCandidate.id)))) return
    if (draft.mealId === deleteCandidate.id) resetDraft()
    setDeleteCandidate(null)
    notify('toast.deleted')
  }

  const exportDiary = async (includePhotos: boolean) => {
    let photoMap: Map<string, string> | undefined
    if (includePhotos) {
      photoMap = new Map()
      for (const meal of mealsRef.current) {
        if (!meal.photoId) continue
        try { const photo = await photos.get(meal.photoId); if (photo) photoMap.set(meal.photoId, photo) } catch { /* the thumbnail stays in the export */ }
      }
    }
    const blob = new Blob([buildExport({ meals: mealsRef.current, goals, settings, body, eatingJournal: loadEatingJournal(kv), myProducts, photos: photoMap })], { type: 'application/json' })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `plate-${localDateKey()}.json`
    document.body.appendChild(link)
    link.click()
    link.remove()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
    notify(photoMap ? 'toast.exportedPhotos' : 'toast.exported', { count: mealsRef.current.length, photos: photoMap ? photoMap.size : 0 })
  }

  const importDiary = async (file: File) => {
    // Size in bytes is checked before the file is read into memory (a 100+ MB string can take a WebView down).
    if (isImportTooLarge(file.size)) { notify('import.error.too_large', { mb: MAX_IMPORT_MB }, 'warn'); return }
    const result = parseImport(await file.text())
    if (!result.ok) { notify(`import.error.${result.error}` as const, { mb: MAX_IMPORT_MB }, 'warn'); return }
    const backupJournal = result.eatingJournal
    if (backupJournal && !mergeEatingJournal(loadEatingJournal(kv), backupJournal)) {
      notify('journal.importConflict', undefined, 'warn')
      return
    }
    const backupBody = result.body
    if (backupBody) {
      try { mergeBody(loadBodyLog(kv), backupBody) } catch (error) {
        if (!(error instanceof WaterIntakeConflictError)) throw error
        notify('body.importConflict', undefined, 'warn')
        return
      }
    }
    const { restore, tooOld } = photosToRestore(result.meals, result.photos, settings.photoRetentionDays)
    const nowIso = new Date().toISOString()
    const incoming: Meal[] = []
    for (const meal of result.meals) {
      const photo = restore.get(meal.id)
      if (!photo) { incoming.push(result.photos.has(meal.id) ? { ...meal, photoPurgedAt: nowIso } : meal); continue }
      const photoId = newId('photo')
      try { await photos.put(photoId, photo); incoming.push({ ...meal, photoId, photoPurgedAt: undefined }) } catch { incoming.push(meal) }
    }
    let merged = { added: 0, replaced: 0 }
    const ok = await updateMeals((current) => { const next = mergeMeals(current, incoming); merged = next; return next.meals })
    if (!ok) {
      for (const meal of incoming) if (meal.photoId) void photos.delete(meal.photoId).catch(() => undefined)
      return
    }
    if (result.goals && saveGoals(kv, result.goals)) setGoals(result.goals)
    if (result.settings) commitSettings({ ...settings, ...result.settings, locale: settings.locale })
    if (backupBody && !await commitBody((current) => mergeBody(current, backupBody), 'body.importConflict')) return
    if (backupJournal && !await commitEatingJournal((current) => mergeEatingJournal(current, backupJournal), 'journal.importConflict')) return
    if (result.myProducts?.length) commitMyProducts(mergeMyProducts(myProductsRef.current, result.myProducts))
    if (result.renamed || tooOld) notify('toast.importedNotes', { added: merged.added, replaced: merged.replaced, skipped: result.skipped, renamed: result.renamed, old: tooOld })
    else notify('toast.imported', { added: merged.added, replaced: merged.replaced, skipped: result.skipped })
    void warnIfStorageHigh()
  }

  const saveGoalsAndState = (next: Goals) => {
    if (saveGoals(kv, next)) setGoals(next)
    else notify('toast.storageFull', undefined, 'warn')
  }

  const pendingCount = meals.filter((meal) => meal.status === 'pending').length
  const todayKey = localDateKey()
  const today = dayTotals(meals, todayKey, settings)
  const hasToday = meals.some((meal) => meal.date === localDateKey() && meal.status === 'done')

  const navButton = (target: View, icon: ReactNode, label: string, dot = false) => (
    <button className={view === target ? 'active' : ''} aria-current={view === target ? 'page' : undefined} onClick={() => { setView(target); window.scrollTo({ top: 0 }) }}>{icon}<span>{label}</span>{dot && <i aria-hidden="true" />}</button>
  )

  return (
    <I18nContext.Provider value={i18n}>
      <div className={`app-shell ${view === 'analysis' && draft.dishCode && !draft.review && !analyzing ? 'with-save-bar' : ''}`}>
        <header className="app-header">
          <div className="header-inner">
            <button className="brand" onClick={newAnalysis}><span className="brand-mark"><Leaf size={21} /></span><span>{t('app.brand')}</span><span className="visually-hidden"> {t('nav.brandLabel')}</span></button>
            <nav className="main-nav" aria-label={t('nav.label')}>
              {navButton('analysis', <Camera size={18} />, t('nav.analysis'))}
              {navButton('diary', <CalendarDays size={18} />, t('nav.diary'), hasToday || pendingCount > 0)}
              {navButton('stats', <BarChart3 size={18} />, t('nav.stats'))}
              {navButton('guide', <BookOpen size={18} />, t('nav.guide'))}
            </nav>
          </div>
        </header>

        {notices.length > 0 && (
          <div className="notice-stack">{notices.map((notice, index) => (
            <div className="data-notice" role="alert" key={`${notice.kind}-${index}`}>
              <TriangleAlert size={18} />
              <p>{t(`notice.${notice.kind}` as const, { count: notice.count ?? 0 })}{notice.backupKey ? ` ${t('notice.backup', { key: notice.backupKey })}` : ''}</p>
              <button className="icon-button" onClick={() => setNotices((current) => current.filter((_, i) => i !== index))} aria-label={t('common.close')}><X size={16} /></button>
            </div>
          ))}</div>
        )}

        <ErrorBoundary onReset={newAnalysis}>
          {!ready && <main className="page-shell app-loading" aria-busy="true"><p role="status">{t('app.loading')}</p></main>}
          {ready && view === 'analysis' && <AnalysisView
            draft={draft}
            analyzing={analyzing}
            error={error}
            pendingCount={pendingCount}
            onPhoto={loadPhoto}
            onCapturePhoto={config.capturePhoto ? () => openHostPhoto('capturePhoto') : undefined}
            onPickPhoto={config.pickPhoto ? () => openHostPhoto('pickPhoto') : undefined}
            onSample={loadSample}
            onAnalyze={analyze}
            onCancel={cancelAnalysis}
            onAcceptReview={acceptReview}
            reviewItems={reviewItems}
            correctionSession={correctionSession}
            onApplyCorrection={applyMealCorrection}
            dictate={config.dictateMeal}
            transcribe={config.transcribeMeal}
            onPickAlternative={pickAlternative}
            onOpenAdd={openAdd}
            onPortionChange={changePortion}
            onWeightChange={changeWeight}
            onRemove={removeItem}
            onMealTypeChange={(mealType) => setDraft((current) => ({ ...current, mealType }))}
            onConsumedDateChange={(date) => { if (date) setDraft((current) => ({ ...current, date })) }}
            consumedTime={draft.consumedTime ?? ''}
            onConsumedTimeChange={(consumedTime) => setDraft((current) => ({ ...current, consumedTime }))}
            onSave={saveMeal}
            onReset={newAnalysis}
            meals={meals}
            today={{ nutrition: today.nutrition, meals: today.counted.length }}
            goals={goals}
            water={waterForDay(body, todayKey)}
            waterGoal={settings.waterGoal}
            onOpenDiary={() => { setDiaryDate(todayKey); setView('diary'); window.scrollTo({ top: 0 }) }}
            onUnitChange={changeUnit}
            onCountChange={changeCount}
          />}
          {ready && view === 'diary' && <DiaryView
            meals={meals}
            date={diaryDate}
            goals={goals}
            online={online}
            syncing={syncing}
            onDateChange={setDiaryDate}
            onOpenGoals={() => setGoalsOpen(true)}
            onDeleteMeal={setDeleteCandidate}
            onEditMeal={editMeal}
            onRepeatMeal={repeatMeal}
            journalPanel={<EatingJournalPanel key={'journal-' + diaryDate}
              journal={eatingJournal} hungerSummary={summarizeHunger(eatingJournal, meals, new Date())}
              today={diaryDate === todayKey} date={diaryDate} readOnly={readOnly}
              elapsedSinceMeal={(entry) => hungerMinutesForSignal(entry, meals)}
              onSignal={(kind) => commitEatingJournal((current) => recordSignal(current, mealsRef.current, kind, new Date()))}
              onSettings={(next) => commitEatingJournal((current) => {
                const before = eatingJournal.settings
                const windowChanged = next.window?.start !== before.window?.start || next.window?.end !== before.window?.end
                return setEatingSettings(current, {
                  goal: next.goal !== before.goal ? next.goal : current.settings.goal,
                  reminders: next.reminders !== before.reminders ? next.reminders : current.settings.reminders,
                  window: windowChanged ? next.window : current.settings.window,
                })
              })}
              onStartFast={() => commitEatingJournal((current) => startFast(current, new Date()))}
              onStopFast={() => commitEatingJournal((current) => stopFast(current, new Date()))}
              onMeasurement={(values) => commitEatingJournal((current) => recordMeasurement(current, values, new Date()))}
            />}
            onNewAnalysis={newAnalysis}
            onRetryQueue={() => void runQueue(true)}
            readOnly={readOnly}
            onExport={(includePhotos) => void exportDiary(includePhotos)}
            onImport={importDiary}
            settings={settings}
            body={body}
            onAddWater={addDrink}
            onEditWater={editDrink}
            onDeleteWater={deleteDrink}
            onCupMl={(waterCupMl) => { commitSettings({ ...loadSettings(kv).settings, waterCupMl }) }}
            onDictateWater={dictateMeal ? (signal) => dictateMeal({ locale, signal }) : undefined}
            onWeight={(kg) => void commitBody((current) => setWeight(current, diaryDate, kg))}
            onOpenSettings={() => setSettingsOpen(true)}
          />}
          {ready && view === 'stats' && <StatsView meals={meals} body={body} goals={goals} settings={settings} />}
          {ready && view === 'guide' && <GuideView goals={goals} settings={settings} threshold={config.confidenceThreshold} providerReady={config.source !== 'none'} onOpenGoals={() => setGoalsOpen(true)} onNewAnalysis={newAnalysis} />}
        </ErrorBoundary>

        <footer className="app-footer"><span>{t('app.brand')}</span><p>{t('footer.disclaimer')}</p><button onClick={() => setView('guide')}>{t('footer.how')}</button><FeedbackControl send={config.sendFeedback} /></footer>

        {addModal && <AddFoodModal key={addModal.key ?? 0} initialTab={addModal.tab} initialQuery={addModal.query} prefill={addModal.prefill} onAdd={addItem} onPickDish={pickDish} onClose={() => setAddModal(null)}
          myProducts={myProducts} onSaveMine={saveMine} onRemoveMine={removeMine} scanAvailable={Boolean(config.scanBarcode)} scanning={scanning} onScan={() => void scanBarcode()} />}
        {settingsOpen && <SettingsModal settings={settings} onSave={commitSettings} onClose={() => setSettingsOpen(false)} />}
        {goalsOpen && <GoalsModal goals={goals} onSave={saveGoalsAndState} onClose={() => setGoalsOpen(false)} />}
        {deleteCandidate && <Modal title={t('delete.title')} description={deleteCandidate.dishCode === 'provider' ? deleteCandidate.dishLabel : dishName(deleteCandidate.dishCode, locale)} onClose={() => setDeleteCandidate(null)}><div className="delete-confirm"><p>{t('delete.body')}</p><div><button className="button button-outline" onClick={() => setDeleteCandidate(null)}>{t('common.cancel')}</button><button className="button button-danger" onClick={confirmDelete}><Trash2 size={17} /> {t('delete.confirm')}</button></div></div></Modal>}
        {toast && <div className={`toast toast-${toast.tone}`} role="status" key={toast.id}>{toast.tone === 'ok' ? <Check size={18} /> : <TriangleAlert size={18} />}<span>{t(toast.key, toast.params)}</span><button onClick={() => setToast(null)} aria-label={t('common.closeToast')}>×</button></div>}
      </div>
    </I18nContext.Provider>
  )
}

