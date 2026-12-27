import { useCallback, useEffect, useRef, useState } from 'react'
import { ArrowLeft, Heart, Orbit, Play, RotateCcw, Shield, Trophy } from 'lucide-react'
import { Link, useNavigate } from 'react-router'
import { toast } from 'sonner'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { arcadeWords } from '@/data/lessons'
import { useAppState } from '@/hooks/useAppState'
import { buildSessionResult, type KeyEntry } from '@/lib/metrics'
import { createId } from '@/lib/storage'
import type { SessionResult } from '@/types'

interface Entity { id: number; word: string; x: number; y: number; speed: number }
const ROUND_MS = 60000

export default function OrbitGame() {
  const navigate = useNavigate()
  const { state, recordSession } = useAppState()
  const [entities, setEntities] = useState<Entity[]>([])
  const [buffer, setBuffer] = useState('')
  const [lives, setLives] = useState(3)
  const [score, setScore] = useState(0)
  const [combo, setCombo] = useState(0)
  const [timeLeft, setTimeLeft] = useState(60)
  const [running, setRunning] = useState(false)
  const [result, setResult] = useState<SessionResult | null>(null)
  const [runId, setRunId] = useState(0)
  const entitiesRef = useRef<Entity[]>([])
  const bufferRef = useRef('')
  const livesRef = useRef(3)
  const scoreRef = useRef(0)
  const comboRef = useRef(0)
  const correctRef = useRef(0)
  const errorsRef = useRef(0)
  const backspacesRef = useRef(0)
  const streakRef = useRef(0)
  const bestRef = useRef(0)
  const entriesRef = useRef<KeyEntry[]>([])
  const startedAtRef = useRef<Date | null>(null)
  const endedRef = useRef(false)
  const nextId = useRef(1)
  const runningRef = useRef(false)

  const finish = useCallback(() => {
    if (endedRef.current || !startedAtRef.current) return
    endedRef.current = true
    runningRef.current = false
    setRunning(false)
    const session = buildSessionResult({ id: createId(), startedAt: startedAtRef.current, endedAt: new Date(), entries: entriesRef.current, correctChars: correctRef.current, errors: errorsRef.current, backspaces: backspacesRef.current, bestStreak: bestRef.current, mode: 'orbit', layout: state.settings.layout, level: 0, score: scoreRef.current })
    void recordSession(session).then((unlocked) => unlocked.forEach((item) => toast.success(`Achievement unlocked — ${item.title}`)))
    setResult(session)
  }, [recordSession, state.settings.layout])

  const start = () => {
    entitiesRef.current = []
    bufferRef.current = ''
    livesRef.current = 3
    scoreRef.current = 0
    comboRef.current = 0
    correctRef.current = 0
    errorsRef.current = 0
    backspacesRef.current = 0
    streakRef.current = 0
    bestRef.current = 0
    entriesRef.current = []
    startedAtRef.current = new Date()
    endedRef.current = false
    nextId.current = 1
    setEntities([]); setBuffer(''); setLives(3); setScore(0); setCombo(0); setTimeLeft(60); setResult(null)
    runningRef.current = true
    setRunning(true)
    setRunId((value) => value + 1)
    if (document.activeElement instanceof HTMLElement) document.activeElement.blur()
  }

  useEffect(() => {
    if (!running) return
    let previous = performance.now()
    let elapsed = 0
    let spawnIn = 300
    const timer = window.setInterval(() => {
      const now = performance.now()
      const delta = Math.min(100, now - previous)
      previous = now
      elapsed += delta
      spawnIn -= delta
      if (spawnIn <= 0) {
        const words = arcadeWords[state.settings.layout]
        const entity: Entity = { id: nextId.current++, word: words[Math.floor(Math.random() * words.length)], x: 5 + Math.random() * 78, y: -4, speed: 5.1 + elapsed / 18000 + Math.random() * 1.5 }
        entitiesRef.current.push(entity)
        spawnIn = Math.max(1050, 2700 - elapsed / 35)
      }
      entitiesRef.current = entitiesRef.current.map((entity) => ({ ...entity, y: entity.y + entity.speed * delta / 1000 }))
      const missed = entitiesRef.current.filter((entity) => entity.y >= 88)
      if (missed.length) {
        livesRef.current = Math.max(0, livesRef.current - missed.length)
        comboRef.current = 0
        streakRef.current = 0
        setLives(livesRef.current); setCombo(0)
        bufferRef.current = ''; setBuffer('')
      }
      entitiesRef.current = entitiesRef.current.filter((entity) => entity.y < 88)
      setEntities([...entitiesRef.current])
      setTimeLeft(Math.max(0, Math.ceil((ROUND_MS - elapsed) / 1000)))
      if (elapsed >= ROUND_MS || livesRef.current <= 0) finish()
    }, 50)
    return () => window.clearInterval(timer)
  }, [running, finish, runId, state.settings.layout])

  useEffect(() => {
    if (!running) return
    const handler = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey || event.repeat) return
      if (event.key === 'Backspace') {
        event.preventDefault()
        bufferRef.current = bufferRef.current.slice(0, -1)
        backspacesRef.current += 1
        entriesRef.current.push({ at: Date.now(), expected: '', actual: 'Backspace', correct: true, backspace: true })
        setBuffer(bufferRef.current)
        return
      }
      if (event.key.length !== 1) return
      event.preventDefault()
      const nextBuffer = bufferRef.current + event.key.toLocaleLowerCase()
      const candidate = entitiesRef.current.find((entity) => entity.word.startsWith(nextBuffer))
      const expected = candidate?.word[bufferRef.current.length] ?? entitiesRef.current[0]?.word[bufferRef.current.length] ?? event.key
      const correct = Boolean(candidate)
      entriesRef.current.push({ at: Date.now(), expected, actual: event.key, correct })
      if (correct) {
        correctRef.current += 1
        streakRef.current += 1
        bestRef.current = Math.max(bestRef.current, streakRef.current)
        bufferRef.current = nextBuffer
        if (candidate && nextBuffer === candidate.word) {
          entitiesRef.current = entitiesRef.current.filter((entity) => entity.id !== candidate!.id)
          scoreRef.current += Math.round(candidate.word.length * 10 * (1 + comboRef.current * 0.12))
          comboRef.current += 1
          bufferRef.current = ''
          setScore(scoreRef.current); setCombo(comboRef.current); setEntities([...entitiesRef.current])
        }
      } else {
        errorsRef.current += 1
        streakRef.current = 0
        comboRef.current = 0
        bufferRef.current = ''
        setCombo(0)
      }
      setBuffer(bufferRef.current)
    }
    window.addEventListener('keydown', handler)
    return () => window.removeEventListener('keydown', handler)
  }, [running, runId])

  return (
    <div className="game-page">
      <header className="game-header"><Link to="/arcade" className="icon-button" aria-label="Back to arcade"><ArrowLeft size={20} /></Link><div><span>Arcade</span><h1>Orbit</h1></div><div className="game-hud"><span><Trophy size={17} />{score}</span><span className="combo">×{combo + 1}</span><span>{Array.from({ length: 3 }).map((_, i) => <Heart key={i} size={18} fill={i < lives ? 'currentColor' : 'none'} className={i < lives ? 'alive' : ''} />)}</span><strong>{timeLeft}</strong></div></header>
      <section className="orbit-arena" aria-label="Orbit game area">
        <div className="stars" aria-hidden="true" />
        <div className="station" aria-hidden="true"><Shield size={36} /><span>STATION</span></div>
        {entities.map((entity) => <div className={`falling-word ${buffer && entity.word.startsWith(buffer) ? 'targeted' : ''}`} key={entity.id} style={{ left: `${entity.x}%`, top: `${entity.y}%` }}><kbd>{entity.word}</kbd><i style={{ width: `${(buffer.length / entity.word.length) * 100}%` }} /></div>)}
        <div className="orbit-input"><span>Input</span><strong>{buffer || '—'}</strong><small>Start typing any word on screen</small></div>
        {!running && !result && <div className="game-start"><Orbit size={44} /><h2>Protect the station</h2><p>Type the falling words before they reach the station. Each word you clear adds to your combo. Miss three words and the game ends.</p><button className="button primary" onClick={start}><Play size={18} />Play</button></div>}
      </section>
      <Dialog open={Boolean(result)} onOpenChange={(open) => { if (!open) navigate('/arcade') }}><DialogContent className="result-dialog"><DialogHeader><DialogTitle>Round over</DialogTitle><DialogDescription>Your results are in your practice history.</DialogDescription></DialogHeader>{result && <div className="result-stats"><div><strong>{result.score}</strong><span>points</span></div><div><strong>{result.wpm}</strong><span>words per minute</span></div><div><strong>{result.accuracy}%</strong><span>accuracy</span></div><div><strong>{result.bestStreak}</strong><span>character streak</span></div></div>}<div className="dialog-actions"><button className="button ghost" onClick={start}><RotateCcw size={17} />Play again</button><button className="button primary" onClick={() => navigate('/arcade')}>Back to arcade</button></div></DialogContent></Dialog>
    </div>
  )
}
