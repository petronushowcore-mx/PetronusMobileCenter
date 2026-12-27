import assert from 'node:assert/strict'
import test from 'node:test'
import { createCoreJsonl, createCoreRecords } from '../src/lib/coreExport.js'

const goals = { calories: 2000, proteinPercent: 20, fatPercent: 30, carbsPercent: 50 }
const nutrition = { calories: 200, protein: 10, fat: 8, carbs: 25, fiber: 4, sugar: 5, saturatedFat: 2, salt: 0.4 }
const meal = {
  id: 'private-id', name: 'private-dish', date: '2026-01-15', dayOffsetMinutes: 60,
  photoId: 'private-photo', image: 'data:image/png;base64,QQ==', ocrText: 'private-label',
  items: [{ name: 'private-item', grams: 250, nutrition }],
}

test('aggregates servings once, without meal, label or photo details', () => {
  const second = { ...meal, id: 'private-second', items: [{ grams: 75, nutrition }] }
  const jsonl = createCoreJsonl([meal, second], goals)
  assert.doesNotMatch(jsonl, /private-|data:image|photoId|ocrText/)
  const rows = jsonl.trim().split('\n').map(line => JSON.parse(line))
  assert.equal(rows.length, 17)
  assert.equal(new Set(rows.map(row => row.external_id)).size, rows.length)
  assert.equal(rows.find(row => row.type === 'nutrition_day').payload.meal_count, 2)
  assert.equal(rows.find(row => row.external_id === '2026-01-15:total:calories').value, 650)
  assert.equal(rows.find(row => row.external_id === '2026-01-15:deviation:calories').value, -1350)
})

test('preserves local midnight and separates days across opposite offsets', () => {
  const next = { ...meal, id: 'next', date: '2026-01-16', dayOffsetMinutes: -210 }
  const rows = createCoreRecords([next, meal], goals)
  assert.equal(rows.length, 34)
  for (const row of rows) {
    const date = row.external_id.slice(0, 10)
    assert.equal(row.payload.date, date)
    assert.equal(row.occurred_at, date + (date === meal.date ? 'T00:00:00+01:00' : 'T00:00:00-03:30'))
  }
})

test('exports all day records at both SQL offset limits', () => {
  for (const [dayOffsetMinutes, suffix] of [[-720, '-12:00'], [840, '+14:00']]) {
    const rows = createCoreRecords([{ ...meal, dayOffsetMinutes }], goals)
    assert.equal(rows.length, 17)
    for (const row of rows) {
      assert.equal(row.occurred_at, meal.date + 'T00:00:00' + suffix)
      assert.equal(row.payload.time_precision, 'day')
      assert.equal(row.payload.day_offset_known, true)
    }
  }
})

test('rejects noninteger and out-of-range day offsets before export', () => {
  for (const dayOffsetMinutes of [-721, -780, 841, 0.5]) {
    assert.throws(() => createCoreRecords([{ ...meal, dayOffsetMinutes }], goals), /local day offset/)
  }
})

test('marks only demo exports and preserves an unknown source offset', () => {
  const demo = createCoreRecords([{ ...meal, dayOffsetMinutes: undefined }], goals, { synthetic: true })
  assert.ok(demo.every(row => row.payload.day_offset_known === false))
  assert.ok(demo.every(row => row.payload.synthetic === true && row.tags.includes('synthetic')))
  assert.ok(createCoreRecords([meal], goals).every(row => !('synthetic' in row.payload) && !row.tags))
})

test('rejects duplicate meals, invalid dates, weights and goals', () => {
  assert.throws(() => createCoreRecords([meal, meal], goals), /ID/)
  assert.throws(() => createCoreRecords([{ ...meal, date: '2026-02-31' }], goals), /date/)
  assert.throws(() => createCoreRecords([{ ...meal, items: [{ grams: 3001, nutrition }] }], goals), /weight/)
  assert.throws(() => createCoreRecords([meal], { ...goals, calories: NaN }), /calories/)
})

test('diary recovery and photo replacement', async t => {
  const { createServer } = await import('vite')
  const vite = await createServer({
    server: { middlewareMode: true, hmr: false, watch: null },
    optimizeDeps: { noDiscovery: true, include: [] },
  })
  try {
    assert.equal(vite.httpServer, null)
    await t.test('portion and diameter changes restore each entered weight after rounding and clipping', async () => {
      const { weighItems, itemsAtScale, portionScale, sumNutrition } = await vite.ssrLoadModule('/src/lib/nutrition.ts')
      const base = portionScale(1, 27)
      const inputs = [42, 2900].map((grams, id) => ({ ...meal.items[0], id: String(id), grams }))
      const entries = weighItems(inputs, base)
      const weights = (portion, size) => itemsAtScale(entries, portionScale(portion, size)).map(item => item.grams)
      assert.deepEqual(weights(.7, 27), [29, 2030])
      assert.deepEqual(weights(1.35, 27), [57, 3000])
      assert.deepEqual(weights(1, 24), [37, 2578])
      assert.deepEqual(weights(1, 27), [42, 2900])
      assert.deepEqual(sumNutrition(itemsAtScale(entries, base)), sumNutrition(inputs))
      entries[1] = { item: { ...inputs[1], grams: 77 }, scale: portionScale(.7, 24) }
      assert.deepEqual(weights(1, 27), [42, 124])
      assert.deepEqual(weights(.7, 24), [26, 77])
    })
    const { readStoredState, writeStoredState, clearStoredState, DiaryConflict, STATE_KEY, LEGACY_MEALS_KEY, LEGACY_GOALS_KEY } = await vite.ssrLoadModule('/src/lib/storage.ts')
    const entry = {
      id: 'm1', name: 'Dish', type: 'Lunch', date: meal.date, createdAt: '2026-01-15T09:00:00Z',
      items: [{ id: 'p1', name: 'Food', grams: 100, source: 'custom', nutrition }],
    }
    const next = { ...entry, date: '2026-01-16', createdAt: '2026-01-16T09:00:00Z' }
    const snapshot = { schemaVersion: 2, meals: [entry], goals }
    const memoryStorage = () => {
      const values = new Map()
      return {
        getItem: key => values.get(key) ?? null,
        setItem: (key, value) => values.set(key, value),
        removeItem: key => values.delete(key),
      }
    }
    await t.test('a photo referenced by a remaining meal is not touched', async () => {
      const { deletePhotoIfUnused } = await vite.ssrLoadModule('/src/lib/photoStore.ts')
      const storage = memoryStorage()
      const shared = { ...entry, photoId: 'common' }
      const two = { ...snapshot, meals: [shared, { ...shared, id: 'm2' }] }
      writeStoredState(storage, two)
      writeStoredState(storage, { ...two, meals: two.meals.slice(1) })
      // This Node environment deliberately has no IndexedDB.
      await deletePhotoIfUnused(storage, 'common')
      storage.setItem(STATE_KEY, '{')
      await assert.rejects(deletePhotoIfUnused(storage, 'common'), /references/)
    })

    await t.test('a migration failure keeps the exact v2 diary with its inline photo available for download', () => {
      const storage = memoryStorage()
      const raw = JSON.stringify({ ...snapshot, meals: [{ ...entry, image: 'data:image/png;base64,QQ==' }] }, null, 2)
      storage.setItem(STATE_KEY, raw)
      const initial = readStoredState(storage)
      assert.equal(initial.migrated, true)
      assert.equal(JSON.parse(initial.rawBackup).current, raw)
      assert.equal(storage.getItem(STATE_KEY), raw)
    })

    await t.test('recovery cannot clear a changed diary or unreadable original', () => {
      for (const key of [STATE_KEY, LEGACY_MEALS_KEY, LEGACY_GOALS_KEY]) {
        const storage = memoryStorage()
        storage.setItem(STATE_KEY, '{broken')
        const original = readStoredState(storage)
        const updated = JSON.stringify(snapshot)
        storage.setItem(key, updated)
        assert.throws(() => clearStoredState(storage, original.rawBackup), DiaryConflict)
        assert.throws(() => clearStoredState(storage, undefined), DiaryConflict)
        assert.equal(storage.getItem(key), updated)
        if (key !== STATE_KEY) assert.equal(storage.getItem(STATE_KEY), '{broken')
      }
    })

    await t.test('recovery can clear the unchanged snapshot after confirmation', () => {
      const storage = memoryStorage()
      storage.setItem(STATE_KEY, '{broken')
      storage.setItem(LEGACY_MEALS_KEY, '[]')
      storage.setItem(LEGACY_GOALS_KEY, '{}')
      clearStoredState(storage, readStoredState(storage).rawBackup)
      assert.equal(readStoredState(storage).status, 'empty')
    })

    await t.test('opens recovery with original bytes for invalid current or legacy storage', async () => {
      for (const [key, field, raw] of [[STATE_KEY, 'current', '{broken'], [LEGACY_MEALS_KEY, 'meals', '{}'], [LEGACY_MEALS_KEY, 'meals', 'null']]) {
        const result = readStoredState({ getItem: name => name === key ? raw : null })
        assert.equal(result.status, 'corrupted')
        assert.equal(JSON.parse(result.rawBackup)[field], raw)
      }
      assert.equal(readStoredState({ getItem: () => null }).status, 'empty')
    })

    for (const [key, field] of [[STATE_KEY, 'current'], [LEGACY_MEALS_KEY, 'meals']]) {
      await t.test(key + ' recovers cross-day duplicate IDs with original bytes', () => {
        const storage = memoryStorage()
        const encode = meals => JSON.stringify(key === STATE_KEY ? { ...snapshot, meals } : meals)
        const valid = [entry, { ...next, id: 'm2' }]
        storage.setItem(key, encode(valid))
        assert.deepEqual(readStoredState(storage).state.meals, valid)
        const raw = encode([entry, next])
        storage.setItem(key, raw)
        const result = readStoredState(storage)
        assert.equal(result.status, 'corrupted')
        assert.equal(result.migrated, false)
        assert.equal(JSON.parse(result.rawBackup)[field], raw)
        assert.equal(storage.getItem(key), raw)
      })
    }

    await t.test('rejects a duplicate ID before replacing the saved diary', () => {
      const storage = memoryStorage()
      const revision = writeStoredState(storage, snapshot)
      const duplicate = { ...snapshot, meals: [entry, next] }
      assert.throws(() => writeStoredState(storage, duplicate, revision), /ID/)
      assert.equal(storage.getItem(STATE_KEY), revision)
    })

    await t.test('validates SQL offset limits on diary write and reload', () => {
      const storage = memoryStorage()
      const withOffset = dayOffsetMinutes => ({ ...snapshot, meals: [{ ...entry, dayOffsetMinutes }] })
      for (const offset of [-720, 840]) {
        writeStoredState(storage, withOffset(offset))
        assert.deepEqual(readStoredState(storage).state, withOffset(offset))
      }
      const revision = storage.getItem(STATE_KEY)
      for (const offset of [-721, 841, 0.5]) {
        const invalid = withOffset(offset)
        assert.throws(() => writeStoredState(storage, invalid))
        assert.equal(storage.getItem(STATE_KEY), revision)
        const raw = JSON.stringify(invalid)
        const result = readStoredState({ getItem: key => key === STATE_KEY ? raw : null })
        assert.equal(result.status, 'corrupted')
        assert.equal(JSON.parse(result.rawBackup).current, raw)
      }
    })

    await t.test('distinguishes known UTC and mixed offsets after diary reload', () => {
      const storage = memoryStorage()
      const utc = { ...entry, dayOffsetMinutes: 0 }
      const other = { ...next, id: 'm2', dayOffsetMinutes: 60 }
      writeStoredState(storage, { ...snapshot, meals: [utc, other, { ...next, id: 'm3', dayOffsetMinutes: -210 }] })
      const state = readStoredState(storage).state
      const rows = createCoreRecords(state.meals, state.goals)
      assert.equal(rows.length, 34)
      for (const row of rows) {
        const date = row.external_id.slice(0, 10)
        assert.equal(row.occurred_at, date + 'T00:00:00+00:00')
        assert.equal(row.payload.time_precision, 'day')
        assert.equal(row.payload.day_offset_known, date === entry.date)
      }
    })

    const { preparePhoto, createRequestGate, dishPredictions, shouldAutoAcceptPrediction } = await vite.ssrLoadModule('/src/lib/analysis.ts')
    await t.test('rejects invalid classifier output and keeps one valid score per dish', () => {
      const invalid = [null, { label: 'toString', score: 1 }, { label: 'manual_meal', score: .99 },
        { label: 'pizza', score: Infinity }, { label: 'pizza', score: 1.1 }, { label: 'sushi', score: -1 }]
      assert.deepEqual(dishPredictions(null), [])
      assert.deepEqual(dishPredictions(invalid), [])
      const low = { label: 'pizza', score: .11 }
      const high = { label: 'sushi', score: .45 }
      assert.deepEqual(dishPredictions([...invalid, low, high, { ...high, score: .02 }]), [high, low])
      assert.equal(shouldAutoAcceptPrediction([low]), false)
      assert.equal(shouldAutoAcceptPrediction([high]), true)
      assert.equal(shouldAutoAcceptPrediction([{ ...high, score: 2 }]), false)
    })
    const { resizeImage } = await vite.ssrLoadModule('/src/lib/nutrition.ts')
    await t.test('only the current decode can unblock saving a photo', async () => {
      const flags = []
      const gate = createRequestGate(value => flags.push(value))
      const accepted = []
      const errors = []
      let finish
      const slow = new Promise(resolve => { finish = resolve })
      const old = preparePhoto(gate, async () => 'late', assert.fail, assert.fail)
      const pending = preparePhoto(gate, () => slow, value => accepted.push(value), assert.fail)
      await old
      assert.equal(flags.at(-1), true)
      finish('chosen')
      await pending
      assert.equal(flags.at(-1), false)
      assert.deepEqual(accepted, ['chosen'])
      await preparePhoto(gate, async () => { throw new Error('decode') }, assert.fail, error => errors.push(error))
      assert.equal(flags.at(-1), false)
      assert.deepEqual(errors, ['decode'])
      const cancelled = preparePhoto(gate, async () => 'cancelled', assert.fail, assert.fail)
      gate.invalidate()
      assert.equal(flags.at(-1), false)
      await cancelled
    })

    await t.test('a rejected photo keeps the draft meal and its edited weight', async () => {
      const draft = { photo: 'old', items: [{ name: 'Apple', grams: 125 }] }
      const errors = []
      const replace = photo => { draft.photo = photo; draft.items = [] }
      const large = { size: 13 * 1024 * 1024, type: 'image/jpeg' }
      await preparePhoto(createRequestGate(), () => resizeImage(large), replace, message => errors.push(message))
      assert.match(errors[0], /12 MB/)
      assert.deepEqual(draft, { photo: 'old', items: [{ name: 'Apple', grams: 125 }] })
    })

    await t.test('a newer photo wins and a cancelled or stale response has no effect', async () => {
      const gate = createRequestGate()
      const accepted = []
      const errors = []
      let finish
      const pending = new Promise(resolve => { finish = resolve })
      const load = decode => preparePhoto(gate, decode, photo => accepted.push(photo), message => errors.push(message))
      const older = load(() => pending)
      assert.deepEqual(accepted, [])
      const failed = load(async () => { throw new Error('stale') })
      await load(async () => 'new')
      finish('old')
      await older
      await failed
      const cancelled = load(async () => 'cancelled')
      gate.invalidate()
      await cancelled
      assert.deepEqual(accepted, ['new'])
      assert.deepEqual(errors, [])
    })
  } finally {
    await vite.close()
  }
})

test('missing and legacy nutrients retain the slot without reporting a zero', () => {
  const item = { ...meal.items[0], source: 'custom', nutrition: { ...nutrition, protein: 0 } }
  const exportRows = (items) => createCoreRecords([{ ...meal, items }], goals, { synthetic: true })
  const total = (rows) => rows.find(row => row.external_id === meal.date + ':total:protein')
  const gap = { ...item, missingNutrients: ['protein'] }
  const known = { ...item, missingNutrients: [] }
  const old = total(exportRows([item]))
  assert.equal(old.payload.coverage.unverified_items, 1)
  assert.equal(old.type, 'nutrition_coverage')
  const absent = total(exportRows([gap]))
  assert.equal(absent.payload.coverage.missing_items, 1)
  assert.equal(absent.unit, 'items')
  const zero = total(exportRows([known]))
  assert.equal(zero.type, 'nutrition_total')
  assert.equal(zero.value, 0)
  assert.equal(zero.unit, 'g')
  const rows = exportRows([gap, meal.items[0]])
  assert.equal(rows.length, 17)
  assert.equal(total(rows).value, 1)
  assert.equal(total(rows).payload.coverage.complete, false)
  assert.equal(rows.find(row => row.external_id.endsWith(':deviation:protein')).type, 'nutrition_coverage')
  assert.equal(rows.find(row => row.external_id.endsWith(':goal:protein')).value, 100)
  assert.equal(rows[0].payload.nutrition.protein, null)
  assert.equal(rows[0].payload.deviations.protein, null)
  assert.equal(rows[0].payload.nutrition.calories, 1000)
  assert.equal(total(exportRows([])).payload.coverage.empty_meals, 1)
  assert.throws(() => exportRows([{ ...gap, missingNutrients: ['salt'] }]))
  assert.throws(() => exportRows([{ ...gap, missingNutrients: ['protein', 'protein'] }]))
  assert.throws(() => exportRows([{ ...gap, missingNutrients: ['calories'] }]))
})

test('exports a confirmed trace separately from zero and a missing value', () => {
  const total = (salt, missingNutrients) => {
    const item = { source: 'custom', grams: 1, nutrition: { ...nutrition, salt }, missingNutrients }
    const rows = createCoreRecords([{ ...meal, items: [item] }], goals, { synthetic: true })
    return rows.find(row => row.external_id.endsWith(':total:salt'))
  }
  assert.equal(total(0.04, []).value, 0.0004)
  assert.equal(total(0.07, []).value, 0.0007)
  assert.equal(total(0, []).value, 0)
  assert.equal(total(0, []).type, 'nutrition_total')
  assert.equal(total(0, ['salt']).type, 'nutrition_coverage')
})

test('whole recipes keep their mass across selection, resizing and editing', async () => {
  const { createServer } = await import('vite')
  const vite = await createServer({
    server: { middlewareMode: true, hmr: false, watch: null },
    optimizeDeps: { noDiscovery: true, include: [] },
  })
  try {
    const { DISHES } = await vite.ssrLoadModule('/src/data/foods.ts')
    const { editableItems, itemsAtScale, itemsFromDish, portionScale, sumNutrition, totalGrams, weighDish } =
      await vite.ssrLoadModule('/src/lib/nutrition.ts')
    const base = portionScale(1, 27)
    const large = portionScale(1.35, 27)
    assert.deepEqual(itemsFromDish(DISHES.apple_pie).map(i => i.grams), [46, 52, 19, 13])
    const selected = weighDish(DISHES.caesar_salad, base)
    const shown = itemsAtScale(selected, large)
    assert.equal(totalGrams(shown), 378)
    assert.deepEqual(shown.map(i => i.grams), weighDish(DISHES.caesar_salad, large).map(e => e.item.grams))
    assert.ok(Math.abs(sumNutrition(shown).calories - 597.24) < 1e-6)
    const edited = editableItems(selected, large).slice(1)
    assert.deepEqual(edited.map(e => e.item), shown.slice(1))
    assert.equal(editableItems(edited, base), edited)
    assert.deepEqual(itemsAtScale(edited, large), shown.slice(1))
  } finally {
    await vite.close()
  }
})

test('a limit click preserves the base weight and manual input allows fractions', async () => {
  const { createServer } = await import('vite')
  const vite = await createServer({
    server: { middlewareMode: true, hmr: false, watch: null },
    optimizeDeps: { noDiscovery: true, include: [] },
  })
  try {
    const { DISHES, PRODUCT_MAP } = await vite.ssrLoadModule('/src/data/foods.ts')
    const { changeItemWeight, createItem, itemsAtScale, portionScale, weighDish } =
      await vite.ssrLoadModule('/src/lib/nutrition.ts')
    const normal = portionScale(1, 27)
    const large = portionScale(1.35, 27)
    const entries = weighDish(DISHES.caesar_salad, normal)
    const id = entries[0].item.id
    const heavy = changeItemWeight(entries, normal, id, 2500)
    const grams = (scale) => itemsAtScale(heavy, scale)[0].grams
    assert.equal(grams(large), 3000)
    assert.equal(changeItemWeight(heavy, large, id, 3010), heavy)
    assert.equal(grams(normal), 2500)
    assert.equal(changeItemWeight(entries, normal, id, entries[0].item.grams), entries)
    const tiny = changeItemWeight(entries, normal, id, 1.5)
    assert.equal(itemsAtScale(tiny, normal)[0].grams, 1.5)
    assert.equal(createItem(PRODUCT_MAP.apple, 1.5).grams, 1.5)
  } finally {
    await vite.close()
  }
})
