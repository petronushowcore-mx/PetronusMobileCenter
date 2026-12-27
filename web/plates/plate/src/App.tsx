import { useCallback, useEffect, useRef, useState } from 'react'
import { BookOpen, CalendarDays, Camera, Check, Leaf, ShieldCheck, Trash2 } from 'lucide-react'
import AddFoodModal from '@/components/AddFoodModal'
import AnalysisView, { type AnalysisStage } from '@/components/AnalysisView'
import DiaryView from '@/components/DiaryView'
import GoalsModal from '@/components/GoalsModal'
import GuideView from '@/components/GuideView'
import Modal from '@/components/Modal'
import RecoveryScreen from '@/components/RecoveryScreen'
import { DEFAULT_GOALS, DISHES } from '@/data/foods'
import { createRequestGate, dishPredictions, preparePhoto, shouldAutoAcceptPrediction } from '@/lib/analysis'
import { createCoreJsonl } from '@/lib/coreExport'
import {
  changeItemWeight, defaultMealType, editableItems, itemsAtScale, localDateKey, portionScale, resizeImage, weighDish, type WeighedItem,
} from '@/lib/nutrition'
import { persistDiary, upsertMeal } from '@/lib/diary'
import { clearPhotos, deletePhotoIfUnused, migrateLegacyPhotos, photoJournal, recoverPendingPhotos } from '@/lib/photoStore'
import { resetDiary, DiaryConflict, readStoredState, STATE_KEY, withDiaryLock, writeStoredState } from '@/lib/storage'
import type { Goals, Meal, MealItem, Prediction } from '@/types/nutrition'
import './App.css'

type View = 'analysis' | 'diary' | 'guide'
type Toast = { message: string; id: number }
type WorkerResponse =
  | { type: 'progress'; requestId: number; progress: number }
  | { type: 'stage'; requestId: number; stage: AnalysisStage }
  | { type: 'result'; requestId: number; predictions: Prediction[] }
  | { type: 'error'; requestId: number; message: string }

export default function App() {
  const [initialStorage] = useState(() => readStoredState())
  const revision = useRef(initialStorage.revision ?? null)
  const [view, setView] = useState<View>('analysis')
  const [photo, setPhoto] = useState<string | null>(null)
  const [photoChanged, setPhotoChanged] = useState(false)
  const [ingredients, setIngredients] = useState<WeighedItem[]>([])
  const [dishId, setDishId] = useState<string | null>(null)
  const [predictions, setPredictions] = useState<Prediction[]>([])
  const [analyzing, setAnalyzing] = useState(false)
  const [stage, setStage] = useState<AnalysisStage>('idle')
  const [progress, setProgress] = useState(0)
  const [error, setError] = useState('')
  const [portion, setPortion] = useState(1)
  const [plateSize, setPlateSize] = useState(27)
  const scale = portionScale(portion, plateSize)
  const items = itemsAtScale(ingredients, scale)
  const [mealType, setMealType] = useState(defaultMealType())
  const [currentMealId, setCurrentMealId] = useState<string | null>(null)
  const [meals, setMeals] = useState<Meal[]>(initialStorage.state.meals)
  const [goals, setGoals] = useState<Goals>(initialStorage.state.goals ?? DEFAULT_GOALS)
  const [diaryDate, setDiaryDate] = useState(localDateKey())
  const [addOpen, setAddOpen] = useState(false)
  const [goalsOpen, setGoalsOpen] = useState(false)
  const [deleteCandidate, setDeleteCandidate] = useState<Meal | null>(null)
  const [toast, setToast] = useState<Toast | null>(null)
  const [saving, setSaving] = useState(false)
  const [storageReady, setStorageReady] = useState(false)
  const [storageWarning, setStorageWarning] = useState('')
  const [storageIssue, setStorageIssue] = useState<string | null>(() => (
    initialStorage.status === 'corrupted' || initialStorage.status === 'unavailable'
      ? initialStorage.message ?? 'Local storage is unavailable.'
      : null
  ))
  const workerRef = useRef<Worker | null>(null)
  const requestGateRef = useRef(createRequestGate())
  const [photoLoading, setPhotoLoading] = useState(false)
  const [photoLoads] = useState(() => createRequestGate(setPhotoLoading))
  const toastCounter = useRef(0)

  const notify = useCallback((message: string) => {
    toastCounter.current += 1
    setToast({ message, id: toastCounter.current })
  }, [])

  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(null), 3500)
    return () => window.clearTimeout(timer)
  }, [toast])

  useEffect(() => {
    if (storageIssue) return
    let active = true
    const prepareStorage = async () => {
      try {
        const journal = photoJournal(localStorage)
        if (!initialStorage.migrated && journal) {
          await withDiaryLock(() => recoverPendingPhotos(journal))
        }
        if (initialStorage.migrated) {
          await withDiaryLock(async () => {
            if (!active) return
            await recoverPendingPhotos(journal)
            if (!active) return
            const current = readStoredState(localStorage)
            if (current.status !== 'ok') throw new DiaryConflict()
            if (!current.migrated) {
              revision.current = current.revision ?? null
              setMeals(current.state.meals)
              setGoals(current.state.goals)
              return
            }
            const migratedMeals = await migrateLegacyPhotos(current.state.meals, (meals) => {
              if (!active) return false
              revision.current = writeStoredState(localStorage, { ...current.state, meals }, current.revision)
              return true
            }, journal)
            if (!active) return
            setMeals(migratedMeals)
            setGoals(current.state.goals)
            notify('Updated the diary format.')
          })
        }
        if (active) setStorageReady(true)
      } catch {
        if (active) setStorageIssue('Could not update the diary. The original entries are safe.')
      }
    }
    void prepareStorage()
    return () => { active = false }
  }, [initialStorage, notify, storageIssue])

  useEffect(() => {
    const onStorage = (event: StorageEvent) => {
      if ((event.key === STATE_KEY || event.key === null) && event.newValue !== revision.current) {
        setStorageWarning(new DiaryConflict().message)
      }
    }
    window.addEventListener('storage', onStorage)
    return () => window.removeEventListener('storage', onStorage)
  }, [])

  const commit = async (nextMeals: Meal[], nextGoals: Goals, newPhoto?: { id: string; image: string }) => {
    try {
      revision.current = await persistDiary(localStorage, {
        schemaVersion: 2, meals: nextMeals, goals: nextGoals,
      }, revision.current, newPhoto)
      setMeals(nextMeals)
      setGoals(nextGoals)
      setStorageWarning('')
    } catch (reason) {
      if (reason instanceof DiaryConflict) throw reason
      throw new Error('Could not save your diary. Check storage access and available space.')
    }
  }

  useEffect(() => () => {
    photoLoads.invalidate()
    requestGateRef.current.invalidate()
    workerRef.current?.terminate()
  }, [photoLoads])

  const cancelWorker = useCallback(() => {
    requestGateRef.current.invalidate()
    workerRef.current?.terminate()
    workerRef.current = null
  }, [])

  const resetAnalysis = useCallback((nextPhoto: string | null = null) => {
    photoLoads.invalidate()
    cancelWorker()
    setPhotoChanged(false)
    setPhoto(nextPhoto)
    setIngredients([])
    setDishId(null)
    setPredictions([])
    setAnalyzing(false)
    setStage('idle')
    setProgress(0)
    setError('')
    setPortion(1)
    setPlateSize(27)
    setCurrentMealId(null)
    setMealType(defaultMealType())
  }, [cancelWorker, photoLoads])

  const newAnalysis = () => {
    resetAnalysis()
    setView('analysis')
    window.scrollTo({ top: 0, behavior: 'smooth' })
  }

  const loadPhoto = (file: File) => {
    if (saving || analyzing) return
    return preparePhoto(photoLoads, () => resizeImage(file), nextPhoto => {
      if (dishId === 'manual_meal') {
        setPredictions([])
        setPhoto(nextPhoto)
        setPhotoChanged(true)
        setError('')
        return
      }
      if (items.length && !window.confirm('Start a new analysis with this photo? This will clear your current ingredients.')) return
      resetAnalysis(nextPhoto)
    }, setError)
  }

  const loadSample = () => {
    resetAnalysis()
    setDishId('caesar_salad')
    setIngredients(weighDish(DISHES.caesar_salad, portionScale(1, 27)))
  }

  const stopAnalysis = () => {
    cancelWorker()
    setAnalyzing(false)
    setStage('idle')
    setProgress(0)
  }

  const analyze = () => {
    if (!photo || analyzing || photoLoading) return
    photoLoads.invalidate()
    const requestId = requestGateRef.current.next()
    setAnalyzing(true)
    setError('')
    setProgress(0)
    setStage('model')
    setIngredients([])
    setDishId(null)
    setPredictions([])

    // A failed ONNX session can leave this worker's initialization chain rejected.
    // Retry with a new worker, keeping the decoded photo in the editor.
    const fail = () => {
      if (!requestGateRef.current.isCurrent(requestId)) return
      stopAnalysis()
      setError('Could not recognise the dish. The first model download requires an internet connection. Try again or enter the ingredients manually.')
    }

    try {
      const worker = workerRef.current ?? new Worker(new URL('./workers/foodClassifier.worker.ts', import.meta.url), { type: 'module' })
      workerRef.current = worker
      worker.onerror = fail
      worker.onmessageerror = fail
      worker.onmessage = (event: MessageEvent<WorkerResponse>) => {
        if (!requestGateRef.current.isCurrent(requestId)) return
        const data = event.data
        if (!data || typeof data.requestId !== 'number') return fail()
        if (data.requestId !== requestId) return
        if (data.type === 'progress') {
          if (Number.isFinite(data.progress)) setProgress(Math.max(0, Math.min(100, data.progress)))
          return
        }
        if (data.type === 'stage') {
          setStage(data.stage)
          return
        }
        if (data.type !== 'result') return fail()

        const nextPredictions = dishPredictions(data.predictions)
        if (!nextPredictions.length) return fail()
        requestGateRef.current.invalidate()
        setPredictions(nextPredictions)
        if (shouldAutoAcceptPrediction(nextPredictions)) {
          const best = nextPredictions[0]
          setDishId(best.label)
          setIngredients(weighDish(DISHES[best.label], scale))
        }
        setAnalyzing(false)
        setStage('idle')
      }
      worker.postMessage({ type: 'analyze', image: photo, requestId })
    } catch {
      fail()
    }
  }

  const changeDish = (nextDishId: string) => {
    if (!DISHES[nextDishId] || nextDishId === 'manual_meal') return
    if (items.length && !window.confirm('Replace the current ingredients with the selected recipe?')) return
    photoLoads.invalidate()
    setDishId(nextDishId)
    setIngredients(weighDish(DISHES[nextDishId], scale))
    setError('')
  }

  const updateWeight = (id: string, grams: number) => {
    if (dishId !== 'manual_meal') photoLoads.invalidate()
    setIngredients(current => changeItemWeight(current, scale, id, grams))
  }

  const removeItem = (id: string) => {
    if (dishId !== 'manual_meal') photoLoads.invalidate()
    setIngredients((current) => editableItems(current, scale).filter(({ item }) => item.id !== id))
  }

  const openAdd = () => {
    if (dishId !== 'manual_meal') photoLoads.invalidate()
    if (!dishId) setDishId('manual_meal')
    setAddOpen(true)
  }

  const addItem = (item: MealItem) => {
    setIngredients((current) => [...editableItems(current, scale), { item, scale }])
    notify(`${item.name} added`)
  }

  const saveMeal = async () => {
    if (!items.length || !dishId || saving || photoLoading) return
    photoLoads.invalidate()
    setSaving(true)
    setError('')
    const existing = meals.find((meal) => meal.id === currentMealId)
    const now = new Date()
    const id = existing?.id ?? `meal-${now.getTime()}-${crypto.getRandomValues(new Uint32Array(1))[0]}`
    const date = existing?.date ?? localDateKey(now)
    const previousPhoto = existing?.photoId
    const newPhoto = photo && (!existing || photoChanged)
      ? { id: existing ? `photo-${crypto.getRandomValues(new Uint32Array(4)).join('-')}` : `photo-${id}`, image: photo }
      : undefined
    try {
      const meal: Meal = {
        id,
        date,
        dayOffsetMinutes: existing ? existing.dayOffsetMinutes : -new Date(date + 'T00:00:00').getTimezoneOffset(),
        createdAt: existing?.createdAt ?? now.toISOString(),
        type: mealType,
        name: DISHES[dishId]?.name ?? 'Meal',
        items,
        photoId: newPhoto?.id ?? previousPhoto,
        confidence: predictions.find((prediction) => prediction.label === dishId)?.score,
      }
      await commit(upsertMeal(meals, meal), goals, newPhoto)
      setCurrentMealId(id)
      setPhotoChanged(false)
      setDiaryDate(meal.date)
      setView('diary')
      notify(existing ? 'Changes saved' : 'Meal added to your diary')
      if (newPhoto && previousPhoto) {
        try {
          await deletePhotoIfUnused(localStorage, previousPhoto)
        } catch {
          setStorageWarning('Saved the new photo. The browser could not confirm deletion of the previous photo.')
        }
      }
      window.scrollTo({ top: 0, behavior: 'smooth' })
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : 'Could not save the entry.')
    } finally {
      setSaving(false)
    }
  }

  const confirmDelete = async () => {
    if (!deleteCandidate || saving) return
    const candidate = deleteCandidate
    setSaving(true)
    setDeleteCandidate(null)
    try {
      await commit(meals.filter((meal) => meal.id !== candidate.id), goals)
      if (currentMealId === candidate.id) setCurrentMealId(null)
      if (candidate.photoId) {
        try {
          await deletePhotoIfUnused(localStorage, candidate.photoId)
        } catch {
          setStorageWarning('Entry deleted. The browser could not confirm deletion of the photo.')
        }
      }
      notify('Entry deleted')
    } catch (reason) {
      setStorageWarning(reason instanceof Error ? reason.message : 'Could not delete the entry.')
    } finally {
      setSaving(false)
    }
  }

  const exportDiary = async () => {
    const expected = revision.current
    try {
      await withDiaryLock(() => {
        const current = readStoredState()
        if (current.status === 'unavailable' || current.status === 'corrupted') {
          throw new Error(current.message || 'Could not read the diary.')
        }
        if (current.migrated || current.revision !== expected || expected !== revision.current) {
          throw new DiaryConflict()
        }
        const jsonl = createCoreJsonl(current.state.meals, current.state.goals)
        const url = URL.createObjectURL(new Blob([jsonl], { type: 'application/x-ndjson;charset=utf-8' }))
        try {
          const link = document.createElement('a')
          link.href = url
          link.download = 'plate-core.jsonl'
          link.click()
        } finally {
          URL.revokeObjectURL(url)
        }
        notify(current.state.meals.length ? 'Diary exported as JSONL without photos' : 'Exported an empty JSONL file')
      })
    } catch (reason) {
      setStorageWarning(reason instanceof DiaryConflict
        ? 'Your diary changed. Refresh the page before exporting. No file was created.'
        : reason instanceof Error ? reason.message : 'Review your entries before exporting.')
    }
  }

  const resetStorage = () => {
    void (async () => {
      cancelWorker()
      try {
        await withDiaryLock(async () => {
          await resetDiary(localStorage, initialStorage.rawBackup, () => clearPhotos(localStorage))
        })
        window.location.reload()
      } catch (reason) {
        setStorageWarning(reason instanceof DiaryConflict
          ? 'Your diary changed in another tab. Deletion cancelled. Open the latest version.'
          : 'The browser could not confirm the reset. Check storage access and refresh the page.')
      }
    })()
  }

  if (storageIssue) {
    return <RecoveryScreen message={storageWarning || storageIssue} rawBackup={initialStorage.rawBackup}
      onReset={initialStorage.rawBackup && !storageWarning ? resetStorage : undefined} />
  }
  if (!storageReady) {
    return <main className="recovery-screen"><section className="recovery-panel"><span className="overline">LOCAL STORAGE</span><h1>Preparing your diary</h1><p>Checking the data format and moving older photos to IndexedDB.</p></section></main>
  }

  return (
    <div className="app-shell" inert={saving}>
      <header className="app-header">
        <div className="header-inner">
          <button className="brand" onClick={newAnalysis} aria-label="Plate — new analysis"><span className="brand-mark"><Leaf size={21} /></span><span>plate<span className="brand-dot">.</span></span></button>
          <nav className="main-nav" aria-label="Main navigation">
            <button className={view === 'analysis' ? 'active' : ''} onClick={() => setView('analysis')}><Camera size={18} /><span>Analysis</span></button>
            <button className={view === 'diary' ? 'active' : ''} onClick={() => setView('diary')}><CalendarDays size={18} /><span>Diary</span>{meals.some((meal) => meal.date === localDateKey()) && <i />}</button>
            <button className={view === 'guide' ? 'active' : ''} onClick={() => setView('guide')}><BookOpen size={18} /><span>Targets and sources</span></button>
          </nav>
          <div className="header-local"><ShieldCheck size={17} /><span>Data stored in this browser</span></div>
        </div>
      </header>

      {storageWarning && <div className="storage-warning" role="alert">{storageWarning}</div>}

      {view === 'analysis' && <AnalysisView
        photo={photo}
        photoLoading={photoLoading}
        items={items}
        dishId={dishId}
        predictions={predictions}
        analyzing={analyzing}
        stage={stage}
        progress={progress}
        error={error}
        portion={portion}
        plateSize={plateSize}
        mealType={mealType}
        saving={saving}
        editing={currentMealId !== null}
        onPhoto={loadPhoto}
        onSample={loadSample}
        onAnalyze={analyze}
        onCancelAnalysis={stopAnalysis}
        onDishChange={changeDish}
        onPortionChange={setPortion}
        onPlateChange={setPlateSize}
        onWeightChange={updateWeight}
        onRemove={removeItem}
        onOpenAdd={openAdd}
        onMealTypeChange={setMealType}
        onSave={saveMeal}
      />}
      {view === 'diary' && <DiaryView meals={meals} date={diaryDate} goals={goals} onDateChange={setDiaryDate} onOpenGoals={() => setGoalsOpen(true)} onDeleteMeal={setDeleteCandidate} onNewAnalysis={newAnalysis} onExport={exportDiary} />}
      {view === 'guide' && <GuideView goals={goals} onOpenGoals={() => setGoalsOpen(true)} onNewAnalysis={newAnalysis} />}

      <footer className="app-footer"><span>plate.</span><p>Nutrition estimates are for information only.</p><button onClick={() => setView('guide')}>How estimates work</button></footer>

      {addOpen && <AddFoodModal onAdd={addItem} onClose={() => setAddOpen(false)} />}
      {goalsOpen && <GoalsModal goals={goals} onSave={(next) => commit(meals, next)} onClose={() => setGoalsOpen(false)} />}
      {deleteCandidate && <Modal title="Delete entry?" description={deleteCandidate.name} onClose={() => setDeleteCandidate(null)}><div className="delete-confirm"><p>This will permanently remove the meal and all its ingredients from your diary.</p><div><button className="button button-outline" onClick={() => setDeleteCandidate(null)}>Cancel</button><button className="button button-danger" onClick={confirmDelete}><Trash2 size={17} /> Delete</button></div></div></Modal>}
      {toast && <div className="toast" role="status" key={toast.id}><Check size={18} /><span>{toast.message}</span><button onClick={() => setToast(null)} aria-label="Dismiss notification">×</button></div>}
    </div>
  )
}
