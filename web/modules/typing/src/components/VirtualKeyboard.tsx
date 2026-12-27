import type { CSSProperties } from 'react'
import type { Layout } from '@/types'
import { normalizeKey } from '@/lib/metrics'

const rows: Record<Layout, string[][]> = {
  en: [
    ['q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'],
    ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l', ';'],
    ['z', 'x', 'c', 'v', 'b', 'n', 'm', ',', '.'],
  ],
}

type Finger = 'left-pinky' | 'left-ring' | 'left-middle' | 'left-index' | 'right-index' | 'right-middle' | 'right-ring' | 'right-pinky'
const fingerNames: Record<Finger | 'thumb', string> = {
  'left-pinky': 'left little finger', 'left-ring': 'left ring finger', 'left-middle': 'left middle finger', 'left-index': 'left index finger',
  'right-index': 'right index finger', 'right-middle': 'right middle finger', 'right-ring': 'right ring finger', 'right-pinky': 'right little finger', thumb: 'thumb',
}
const fingerByKey: Record<string, Finger> = {
  q: 'left-pinky', a: 'left-pinky', z: 'left-pinky',
  w: 'left-ring', s: 'left-ring', x: 'left-ring',
  e: 'left-middle', d: 'left-middle', c: 'left-middle',
  r: 'left-index', t: 'left-index', f: 'left-index', g: 'left-index', v: 'left-index', b: 'left-index',
  y: 'right-index', u: 'right-index', h: 'right-index', j: 'right-index', n: 'right-index', m: 'right-index',
  i: 'right-middle', k: 'right-middle', ',': 'right-middle',
  o: 'right-ring', l: 'right-ring', '.': 'right-ring',
  p: 'right-pinky', ';': 'right-pinky',
}
const fingerOrder: Finger[] = ['left-pinky', 'left-ring', 'left-middle', 'left-index', 'right-index', 'right-middle', 'right-ring', 'right-pinky']

export function VirtualKeyboard({ layout, nextKey, pressedKey }: { layout: Layout; nextKey: string; pressedKey: string }) {
  const next = normalizeKey(nextKey || '')
  const pressed = normalizeKey(pressedKey || '')
  const isUpper = Boolean(nextKey && nextKey.toLocaleLowerCase() !== nextKey)
  const nextFinger = next === 'space' ? 'thumb' : fingerByKey[next]
  return (
    <div className="keyboard-wrap" aria-label="On-screen keyboard hint">
      <div className="keyboard-hint">
        <span>Next key</span>
        <strong>{nextKey === ' ' ? 'SPACE' : nextKey || '—'}</strong>
        <small>{isUpper ? 'Shift with the other hand + ' : ''}{nextFinger ? fingerNames[nextFinger] : 'keep your fingers on the home row'}</small>
      </div>
      <div className="keyboard-with-legend">
        <div className="keyboard" role="img" aria-label="Keys are colour-coded by finger. The hint is to the left.">
          {rows[layout].map((row, index) => {
            return (
              <div className="keyboard-row" key={index}>
                {row.map((key) => <kbd key={key} title={fingerNames[fingerByKey[key]]} style={{ '--finger': `var(--finger-${fingerByKey[key]})` } as CSSProperties} className={`${next === key ? 'is-next' : ''} ${pressed === key ? 'is-pressed' : ''}`}>{key}</kbd>)}
              </div>
            )
          })}
          <div className="keyboard-row"><kbd className={`space-key ${next === 'space' ? 'is-next' : ''} ${pressed === 'space' ? 'is-pressed' : ''}`} style={{ '--finger': 'var(--finger-thumb)' } as CSSProperties}>space</kbd></div>
        </div>
        <div className="finger-legend" aria-label="Finger colour guide">
          {fingerOrder.map((finger) => <span key={finger} title={fingerNames[finger]}><i style={{ background: `var(--finger-${finger})` }} />{fingerNames[finger]}</span>)}
        </div>
      </div>
    </div>
  )
}
