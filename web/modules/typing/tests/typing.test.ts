import {it,expect} from 'vitest'
import {normalizeKey, calculateActiveMs, percentile} from '@/lib/metrics'
import {sessionsToCsv} from '@/lib/storage'
it('recognizes English capital and space keys',()=>{expect(normalizeKey('A')).toBe('a'); expect(normalizeKey(' ')).toBe('space')})
it('excludes idle periods',()=>expect(calculateActiveMs([0,200,6000,6200].map(at=>({at,actual:'a',expected:'a',correct:true})))).toBe(400))
it('keeps key latency order',()=>expect(percentile([300,200,500,40],95)).toBe(500))
it('quotes a comma and a quote in exported session ids',()=>{const text=sessionsToCsv([{id:'demo,"abc"'} as any]);expect(text.split('\n')[1].startsWith('"demo,""abc"""')).toBe(true)})

import { loadState, exportFile } from '@/lib/storage'
import { vi } from 'vitest'

it('loads the existing local profile without changing it', async () => {
  const prior = { version: 1, profileId: 'original', sessions: [{ id: 'existing' }] }
  const getItem = vi.fn(() => JSON.stringify(prior))
  vi.stubGlobal('window', {})
  vi.stubGlobal('localStorage', { getItem })
  try {
    expect(await loadState()).toMatchObject(prior)
    expect(getItem).toHaveBeenCalledWith('klavish-state-v1')
  } finally { vi.unstubAllGlobals() }
})

it('offers Keys downloads in both formats', async () => {
  const anchor = { href: '', download: '', click: vi.fn() }
  vi.stubGlobal('window', {})
  vi.stubGlobal('document', { createElement: () => anchor })
  try {
    for (const suffix of ['csv', 'json'] as const) {
      expect(await exportFile(suffix, 'sample')).toMatch(new RegExp('^keys-export-[0-9-]+[.]' + suffix + '$'))
    }
    expect(anchor.click).toHaveBeenCalledTimes(2)
  } finally { vi.unstubAllGlobals() }
})
