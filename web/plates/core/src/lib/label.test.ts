import { afterEach, describe, expect, it, vi } from 'vitest'
import { recognizeLabel } from './labelOcr'
import { emptyNutrition, sumNutrition } from './nutrition'
import { calculateLabelPortion, parseLabel, parsePortion } from './label'

const makeWorker = vi.hoisted(() => vi.fn())
vi.mock('tesseract.js', () => ({ createWorker: makeWorker, OEM: { LSTM_ONLY: 1 }, PSM: { SPARSE_TEXT: '11' } }))

describe('local label OCR', () => {
  const file = { type: 'image/png', size: 12 } as File

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.resetAllMocks()
  })

  const incomplete = 'Nutrition per 100 g\n240 kcal\nProtein 5 q\nFa! 12 q\nCarbohydrates 28 g'
  const complete = 'Nutrition per 100 g\n240 kcal\nProtein 5 g\nFat 12 g\nCarbohydrates 28 g'
  const workerFor = (text: string) => ({
    setParameters: vi.fn().mockResolvedValue(undefined),
    recognize: vi.fn().mockResolvedValue({ data: { text } }),
    terminate: vi.fn(),
  })
  const setup = (...pages: string[]) => {
    vi.stubGlobal('window', { location: { href: 'http://127.0.0.1/' } })
    const workers = pages.map(workerFor)
    workers.forEach((worker) => makeWorker.mockResolvedValueOnce(worker))
    return workers
  }

  const unclear = 'Nutrition pcr 100 ml\n150 Kca!\nProtein 4 g\nFa! 6 q\nCarbohydrates 20 g'
  const liquid = 'Nutrition per 100 ml\n150 kcal\nProtein 4 g\nFat 6 g\nCarbohydrates 20 g'

  it('uses a damaged heading only to trigger a second reading', async () => {
    expect(parseLabel(unclear).basis).toBeNull()
    setup(unclear, liquid)
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(liquid)
    expect(makeWorker.mock.calls[1][0]).toEqual(['eng'])
  })

  it.each([liquid.replace('100 ml', '100 g'), liquid.replace('per ', 'pcr ')])(
    'requires a matching and independently confirmed basis on retry %#', async (next) => {
      setup(unclear, next)
      expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(unclear)
      expect(makeWorker).toHaveBeenCalledTimes(2)
    },
  )

  it.each([unclear + '\n100 g\n100 ml', unclear.replace('Nutrition pcr', 'Serving'), unclear.replace('100 ml', '1100 ml')])(
    'does not guess the basis from conflicting units or a portion %#', async (first) => {
      setup(first)
      expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(first)
      expect(makeWorker).toHaveBeenCalledOnce()
    },
  )

  it('retries the incomplete English photo once and keeps the full consistent text', async () => {
    const workers = setup(incomplete, complete)
    const retry = vi.fn()
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal, retry)).toBe(complete)
    expect(makeWorker.mock.calls.map(([languages]) => languages)).toEqual([['eng'], ['eng']])
    expect(retry).toHaveBeenCalledWith('eng')
    expect(workers[0].setParameters).not.toHaveBeenCalled()
    expect(workers[1].setParameters).toHaveBeenCalledWith({ tessedit_pageseg_mode: '11' })
    for (const worker of workers) expect(worker.terminate).toHaveBeenCalledOnce()
  })

  it('recognizes a short label and keeps an explicit zero', async () => {
    const first = 'Per 100 ml\nCalories 48\nFat 0 g\nCarbohydrates 10 g'
    const second = first + '\nProtein 2 g'
    setup(first, second)
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(second)
    expect(makeWorker.mock.calls[1][0]).toEqual(['eng'])
  })

  it.each([
    complete,
    'Per 100 g\nProtein 5 g\nUnreadable 28 g',
    '100 g\n145 kcal\nUnreadable text',
    '240 kcal\nProtein 5 g\nCarbohydrates 28 g',
    'Per 100 g\nPer 100 ml\n240 kcal\nProtein 5 g',
  ])('does not retry a complete or unclear label %s', async (first) => {
    setup(first)
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(first)
    expect(makeWorker).toHaveBeenCalledOnce()
  })

  it.each([
    [incomplete, complete.replace('100 g', '100 ml')],
    [incomplete, complete.replace('240', '204')],
    [incomplete, complete.replace('Protein 5 g', 'Protein 8 g')],
    [incomplete + '\nSalt 0.3 g', complete],
    [incomplete + '\nSugar 0 g', complete + '\nSugar 5 g'],
    [incomplete, complete.replace('Protein 5 g', '')],
    [incomplete, incomplete + '\nSalt 0.2 g'],
  ])('retains the first text if the new reading disagrees or does not fill a required field %#', async (first, next) => {
    setup(first, next)
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(first)
    expect(makeWorker).toHaveBeenCalledTimes(2)
  })

  it('preserves the first draft when the optional retry fails', async () => {
    setup(incomplete)
    makeWorker.mockRejectedValueOnce(new Error('language unavailable'))
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(incomplete)
    expect(makeWorker).toHaveBeenCalledTimes(2)
  })

  it('does not publish the first draft when the user cancels the retry', async () => {
    const [, second] = setup(incomplete, complete)
    second.recognize.mockReturnValue(new Promise(() => {}))
    const controller = new AbortController()
    const result = recognizeLabel(file, vi.fn(), controller.signal)
    await vi.waitFor(() => expect(second.recognize).toHaveBeenCalledOnce())
    controller.abort()
    await expect(result).rejects.toBe(controller.signal.reason)
    expect(second.terminate).toHaveBeenCalledOnce()
  })

  it('keeps the first OCR text when a second pass introduces conflicting numbers', async () => {
    setup(incomplete, complete + '\nFat 0 g')
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(incomplete)
    expect(makeWorker).toHaveBeenCalledTimes(2)
  })

  it('leaves mixed columns in the original text for manual selection', async () => {
    const table = incomplete + '\nPer serving 25 g\n60 kcal'
    setup(table)
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(table)
    expect(makeWorker).toHaveBeenCalledOnce()
  })

  it('rejects a second reading that drops a wrapped milligram unit', async () => {
    const first = incomplete + '\nSalt 25\nmg'
    setup(first, complete + '\nSalt 25 g')
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(first)
    expect(makeWorker).toHaveBeenCalledTimes(2)
  })

  it.each([
    '200–240 kcal',
    '< 240 kcal',
    'Calories: 200 to 240',
  ])('does not let a second reading drop the energy restriction %#', async (energy) => {
    const first = complete.replace('240 kcal', energy)
    setup(first, complete)
    expect(await recognizeLabel(file, vi.fn(), new AbortController().signal)).toBe(first)
    expect(makeWorker).toHaveBeenCalledOnce()
  })

  it('does not load an already cancelled photo', async () => {
    const controller = new AbortController()
    controller.abort()
    await expect(recognizeLabel(file, vi.fn(), controller.signal)).rejects.toBe(controller.signal.reason)
    expect(makeWorker).not.toHaveBeenCalled()
  })

  it('terminates a worker that becomes ready after cancellation without reading the file', async () => {
    vi.stubGlobal('window', { location: { href: 'http://127.0.0.1/' } })
    const controller = new AbortController()
    const worker = { recognize: vi.fn(), terminate: vi.fn() }
    let ready!: () => void
    makeWorker.mockReturnValue(new Promise((resolve) => { ready = () => resolve(worker) }))
    const job = recognizeLabel(file, vi.fn(), controller.signal)
    await vi.waitFor(() => expect(makeWorker).toHaveBeenCalledOnce())
    controller.abort()
    await expect(job).rejects.toBe(controller.signal.reason)
    ready()
    await vi.waitFor(() => expect(worker.terminate).toHaveBeenCalledOnce())
    expect(worker.recognize).not.toHaveBeenCalled()
  })

  it('cancels a pending recognition even when terminate gives no result', async () => {
    vi.stubGlobal('window', { location: { href: 'http://127.0.0.1/' } })
    const worker = { recognize: vi.fn(() => new Promise(() => {})), terminate: vi.fn() }
    makeWorker.mockResolvedValue(worker)
    const controller = new AbortController()
    const progress = vi.fn()
    const job = recognizeLabel(file, progress, controller.signal)
    await vi.waitFor(() => expect(worker.recognize).toHaveBeenCalledOnce())
    controller.abort()
    await expect(job).rejects.toBe(controller.signal.reason)
    makeWorker.mock.calls[0][2].logger({ status: 'recognizing text', progress: 0.9 })
    expect(progress).not.toHaveBeenCalled()
    expect(worker.terminate).toHaveBeenCalledOnce()
  })

  it('reports an initialization error even if the library never resolves createWorker', async () => {
    vi.stubGlobal('window', { location: { href: 'http://127.0.0.1/' } })
    makeWorker.mockReturnValue(new Promise(() => {}))
    const job = recognizeLabel(file, vi.fn(), new AbortController().signal)
    await vi.waitFor(() => expect(makeWorker).toHaveBeenCalledOnce())
    makeWorker.mock.calls[0][2].errorHandler(new Error('fixture language'))
    await expect(job).rejects.toThrow('fixture language')
  })
})

const nutrition = (calories = 240) => ({
  ...emptyNutrition(),
  calories,
  protein: 3.5,
  fat: 12.2,
  carbs: 30.1,
})

describe('energy declarations', () => {
  it.each([
    '200–240 kcal',
    '120-180 kcal',
    'Calories 200—240 kcal',
    '200 kcal – 240 kcal',
    'Calories: 120 to 180',
    'Calories 200 to 240',
    '200\n– 240 kcal',
    '≤418,4 kJ',
    '<5 kcal',
    '> 90 kcal',
    '−20 kcal',
    '-30 kcal',
    '+40 kcal',
    '≈ 220 kcal',
    'under 5 kcal',
    'at most 20 kcal',
    'at least 12 kcal',
    'over 40 kcal',
    'to 10 kcal',
    'at least 40 kcal',
    'less than 5 kcal',
    'up to 60 kcal',
    '0,5..2 kcal',
    '1/2 kcal',
    'Calories: < 5',
    'kcal: 120–180',
    'kcal: −5',
    '200 kcal / 240 kcal',
    '1004 kJ / <240 kcal',
    '< 1004 kJ / 240 kcal',
    '240 kcal ± 5',
    '200…240 kcal',
    'at most\n220 kcal',
  ])('keeps an uncertain amount blank for %s', (energy) => {
    const parsed = parseLabel(['Per 100 g', energy, 'Protein 8 g', 'Fat 8 g', 'Carbohydrates 34 g'].join('\n'))
    expect(parsed.uncertainEnergy).toBe(true)
    expect(parsed.convertedFromKj).toBe(false)
    expect(parsed.basis).toBe('100g')
    expect(parsed.found).toEqual({ protein: 8, fat: 8, carbs: 34 })
    expect(parsed.missing).toEqual(['calories'])
  })

  it.each([
    ['0 kcal', 0],
    ['kcal: 120', 120],
    ['Calories 240', 240],
    ['Calories 240', 240],
    ['418,4 kJ', 100],
    ['1004 kJ / 240 kcal', 240],
    ['240 kcal / 1004 kJ', 240],
    ['240 kcal / 100 g', 240],
    ['240 kcal and sugar < 1 g', 240],
    ['240 kcal\nSalt 25\nmg', 240],
    ['5,5 kcal', 5.5],
  ] as const)('reads exact energy %s', (input, expected) => {
    const parsed = parseLabel(input)
    expect(parsed.uncertainEnergy).toBe(false)
    expect(parsed.found.calories).toBe(expected)
    expect(parsed.missing).not.toContain('calories')
  })
})

describe('label parser', () => {
  it.each([
    ['Salt 25\nmg', 0.025],
    ['Salt 25 \r\n\tMG', 0.025],
    ['Salt 25\nmg', 0.025],
    ['Salt 25\n\n milligrams', 0.025],
    ['Salt 25\nmilligrams', 0.025],
    ['Salt 0,025\ng', 0.025],
    ['Salt 0.025\ngrams', 0.025],
    ['Salt 0\nmg', 0],
    ['Salt 25\u202fmg', 0.025],
  ] as const)('joins a wrapped mass to its own number %#', (input, expected) => {
    expect(parseLabel(input).found.salt).toBe(expected)
  })

  it('keeps a bare number before a wrapped field name', () => {
    expect(parseLabel('Protein 5\nFat\n8 g').found).toMatchObject({ protein: 5, fat: 8 })
  })

  it.each(['mcg', 'µg', 'kg', 'ml', '%', 'mg – 30 mg', 'mg: 10', 'mcg', 'xyz', 'oz'])(
    'does not promote a detached or unsupported unit to grams %s', (suffix) => {
      expect(parseLabel('Salt 25\n' + suffix).found.salt).toBeUndefined()
    },
  )

  it('checks both columns after unit normalization', () => {
    expect(parseLabel('Salt 25\nmg\nSalt 0.025 g').found.salt).toBe(0.025)
    expect(parseLabel('Salt 25\nmg\nSalt 25 g').ambiguous).toBe(true)
  })

  it('does not move the unit of another nutrient to a preceding number', () => {
    expect(parseLabel('Protein 5\nSalt 25\nmg\nSugar 0 g').found).toMatchObject({ protein: 5, salt: 0.025, sugar: 0 })
  })



  it.each([
    'Per serving 25 g | Per 100 g\n60 kcal | 240 kcal\nProtein 2 g | 8 g\nFat 2 g | 8 g\nCarbohydrates 8,5 g | 34 g',
    'Per 100 g | Per serving 25 g\n240 kcal | 60 kcal\nProtein 8 g | 2 g',
    'Per serving 25 ml / Per 100 ml\nCalories 60 240\nFat 2 8',
    'Per 100 ml Per portion\nCalories 240 60\nProtein 8 2',
    'Per 100 g and per 25 g\n60 kcal\nFat 2 g',
    'Per 100 g, per 100 ml\n240 kcal\nFat 8 g',
    'Per 100 g\nProtein 2 g | 8 g',
    'Per 100 g\nProtein 2 | 8\nFat 2 | 8',
    'Per 100 g\nSalt 0,1\t0,4',
    'Per 100 g\nCalories 60\n240 kcal',
    'Per 100 g\nFat 0 g\nFat 8 g',
    'Per 100 ml\nSalt 20 mg\nSalt 0.1 g',
    '100 g\nSugar 1 g\nSugars 0 g',
    'Per 100 g\n200 kJ\n400 kJ',
  ])('does not mix two columns or conflicting readings %#', (input) => {
    const parsed = parseLabel(input)
    expect(parsed.ambiguous).toBe(true)
    expect(parsed.found).toEqual({})
    expect(parsed.nutrition).toEqual(emptyNutrition())
    expect(parsed.basis).toBeNull()
    expect(parsed.missing).toEqual(['calories', 'protein', 'fat', 'carbs'])
  })

  it.each([
    'Portion 25 g. Per 100 g  240 kcal',
    'Serving size 25 g. Per 100 g\n240 kcal',
    'Per 100 g\n1004 kJ / 240 kcal',
    'Per 100 g\nCalories 240\n240 kcal',
    'Calories 1004 kJ / 240 kcal, per 100 g',
    'Per 100 g\n240 kcal\nSaturated fat 2 g',
  ])('accepts a single column and equivalent readings %#', (header) => {
    const parsed = parseLabel(header + '\nProtein 8 g\nFat 8 g\nCarbohydrates 34 g\nSalt 20 mg\nSalt 0.02 g')
    expect(parsed.ambiguous).toBe(false)
    expect(parsed.basis).toBe('100g')
    expect(parsed.found).toMatchObject({ calories: 240, protein: 8, fat: 8, carbs: 34, salt: 0.02 })
    expect(parsed.missing).toEqual([])
  })

  it.each(['Salt 25 mg', 'Salt 25mg', 'Salt: 25 mg', 'Salt 0,025 g'])('converts %s to grams', (line) => {
    expect(parseLabel(line).found.salt).toBe(0.025)
  })

  it.each(['Sugar 2–3 g', 'Sugar 2 - 3 g', 'Sugar 2 g — 3 g', 'Sugar 2 to 3 g', 'Sugar 2 %', 'Sugar 2 mcg'])(
    'does not confirm ambiguous sugar in %s', (line) => {
      expect(parseLabel(line).found.sugar).toBeUndefined()
    },
  )

  it('does not consume a nutrient value before a new energy heading', () => {
    const label = parseLabel('Protein 5\nkcal: 120')
    expect(label.found).toMatchObject({ protein: 5, calories: 120 })
  })

  it('does not treat a nutrient or an ambiguous basis as a confirmed serving', () => {
    expect(parseLabel('Fat 100 g').basis).toBeNull()
    expect(parseLabel('per 1100 ml').basis).toBeNull()
    expect(parseLabel('per 100 g and per 100 ml').basis).toBeNull()
    expect(parseLabel('Per 100 ml').basis).toBe('100ml')
  })

  it('distinguishes a missing sugar value from zero without borrowing salt', () => {
    const gap = parseLabel('Sugar — salt 0,25 g')
    expect(gap.found.sugar).toBeUndefined()
    expect(gap.found.salt).toBe(0.25)
    expect(parseLabel('Sugars: 0 g; salt 0,25 g').found.sugar).toBe(0)
    expect(parseLabel('Sugars: \n Salt: 0.1 g').found.sugar).toBeUndefined()
    expect(parseLabel('Sugar < 0,1 g').found.sugar).toBeUndefined()
  })

  it('does not fill blanks using a following nutrient', () => {
    expect(parseLabel('Fat — saturated fat 5 g').missing).toContain('fat')
    expect(parseLabel('kcal: protein 5 g').missing).toContain('calories')
    expect(parseLabel('Protein: Fat 5 g').missing).toContain('protein')
  })

  it('parses labels with English headings, decimal commas and per-100-gram basis', () => {
    const parsed = parseLabel(`Nutrition per 100 g
      Calories 240 kcal
      Protein 3,5 g
      Fat 12,2 g
      Carbohydrates 30,1 g
      Sugar 5,5 g
      Salt 0,8 g`)
    expect(parsed.basis).toBe('100g')
    expect(parsed.nutrition).toMatchObject({ calories: 240, protein: 3.5, fat: 12.2, carbs: 30.1, sugar: 5.5, salt: 0.8 })
    expect(parsed.missing).toEqual([])
  })

  it('parses English labels and converts kJ to kcal', () => {
    const parsed = parseLabel(`Nutrition per 100 ml
      Energy 418,4 kJ
      Protein 2,5 g
      Fat 10 g
      Carbohydrates 20,5 g`)
    expect(parsed.basis).toBe('100ml')
    expect(parsed.nutrition.calories).toBe(100)
    expect(parsed.convertedFromKj).toBe(true)
    expect(parsed.nutrition).toMatchObject({ protein: 2.5, fat: 10, carbs: 20.5 })
  })

  it('prefers explicit kcal when both kJ and kcal are present', () => {
    const parsed = parseLabel('Energy 836,8 kJ / 200 kcal; protein 1 g; fat 2 g; carbohydrates 3 g; per 100 g')
    expect(parsed.nutrition.calories).toBe(200)
    expect(parsed.convertedFromKj).toBe(false)
  })

  it.each(['saturated fat 5 g; fat 20 g', 'Saturated fat 5 g; Total Fat 20 g'])('separates total fat in %s', (text) => {
    expect(parseLabel(text).found).toMatchObject({ saturatedFat: 5, fat: 20 })
  })

  it('does not infer total fat from saturated fat', () => {
    expect(parseLabel('saturated fat 5 g').missing).toContain('fat')
  })

  it('reports missing fields and unknown basis instead of guessing', () => {
    const parsed = parseLabel('Protein 3 g; fat 2 g')
    expect(parsed.missing).toEqual(['calories', 'carbs'])
    expect(parsed.basis).toBeNull()
  })
})

describe('portion parser', () => {
  it.each([
    ['1 tablespoon', 1, 'tbsp'],
    ['two teaspoons', 2, 'tsp'],
    ['one and a half tablespoons', 1.5, 'tbsp'],
    ['half a teaspoon', 0.5, 'tsp'],
    ['2,5 g', 2.5, 'g'],
    ['20 ml', 20, 'ml'],
    ['1/2 tbsp', 0.5, 'tbsp'],
    ['1 1/2 tablespoons', 1.5, 'tbsp'],
    ['250 ml', 250, 'ml'],
    ['150 g', 150, 'g'],
    ['3000 g', 3000, 'g'],
    [',5 g', 0.5, 'g'],
    ['.25ml', 0.25, 'ml'],
    ['twenty-five grams', 25, 'g'],
    ['one hundred and twenty one grams', 121, 'g'],
    ['two and a half tsp', 2.5, 'tsp'],
    ['1 and a half tbsp', 1.5, 'tbsp'],
    ['five tablespoons', 5, 'tbsp'],
    ['teaspoon', 1, 'tsp'],
    ['TWO HUNDRED millilitres.', 200, 'ml'],
    ['25g.', 25, 'g'],
  ])('parses %s', (input, quantity, unit) => {
    expect(parsePortion(input)).toEqual({ quantity, unit })
  })

  it('rejects unknown units and invalid quantities', () => {
    for (const input of [
      'from 2 to 3 tbsp', '20 g or 100 ml', '20 g 40 g', '20–25 g', 'four five g', 'two or three spoonfuls',
      'g', 'ml', '0 ml', '20 milk', '2 tables', '0,5,6 ml', '–2 tsp', 'minus five grams', '1/2/3 tsp',
    ]) expect(() => parsePortion(input), input).toThrow()
    expect(() => parsePortion('a pinch')).toThrow()
    expect(() => parsePortion('0 g')).toThrow()
    expect(() => parsePortion('3001 ml')).toThrow()
    expect(() => parsePortion('-15 g')).toThrow()
    expect(() => parsePortion('101 tablespoons')).toThrow()
    expect(() => parsePortion('1/0 tablespoons')).toThrow()
  })
})

describe('label portion calculation', () => {
  it('derives the snapshot directly from density even for a trace in a tiny serving', () => {
    const label = { ...nutrition(240), salt: 0.04 }
    const one = calculateLabelPortion('100ml', label, '1 ml', 1)
    expect(one.nutrition.salt).toBe(0.0004)
    expect(one.snapshotNutrition.salt).toBe(0.04)
    const denser = calculateLabelPortion('100ml', label, '1 ml', 1.25)
    expect(denser.snapshotNutrition.salt).toBe(0.032)
    expect(denser.snapshotNutrition).toEqual(calculateLabelPortion('100ml', label, '100 ml', 1.25).snapshotNutrition)
    expect(denser.nutrition.salt).toBe(0.0004)
    expect(calculateLabelPortion('100ml', { ...label, salt: 0 }, '1 ml', 1).nutrition.salt).toBe(0)
  })

  it('uses 15 ml per tablespoon and editable density for a 100 g label', () => {
    const result = calculateLabelPortion('100g', nutrition(), '1 tablespoon', 1)
    expect(result.volumeMl).toBe(15)
    expect(result.grams).toBe(15)
    expect(result.nutrition.calories).toBe(36)
    const denser = calculateLabelPortion('100g', nutrition(), '1 tablespoon', 1.2)
    expect(denser.grams).toBe(18)
    expect(denser.nutrition.calories).toBe(43.2)
    expect(denser.formula).toContain('15 ml × 1.2 g/ml = 18 g')
  })

  it('uses 5 ml per teaspoon and English number words', () => {
    const result = calculateLabelPortion('100g', nutrition(), 'two teaspoons', 1.2)
    expect(result.volumeMl).toBe(10)
    expect(result.grams).toBe(12)
    expect(result.nutrition.calories).toBe(28.8)
  })

  it('calculates a 100 ml label directly by volume and stores a valid per-100-g snapshot', () => {
    const result = calculateLabelPortion('100ml', nutrition(200), '15 ml', 1.5)
    expect(result.nutrition.calories).toBe(30)
    expect(result.grams).toBe(22.5)
    expect(result.snapshotNutrition.calories).toBe(133.333333)
    expect(sumNutrition([{ id: 'label', name: 'Sauce', grams: result.grams, nutrition: result.snapshotNutrition, source: 'custom' }]).calories).toBeCloseTo(30, 5)
  })

  it('converts grams to volume for a 100 ml label', () => {
    const result = calculateLabelPortion('100ml', nutrition(200), '25 g', 1.25)
    expect(result.volumeMl).toBe(20)
    expect(result.nutrition.calories).toBe(40)
  })

  it('rounds totals to three decimal places', () => {
    const result = calculateLabelPortion('100g', nutrition(100), '1 teaspoon', 1)
    expect(result.nutrition.protein).toBe(0.175)
    expect(result.nutrition.carbs).toBe(1.505)
  })

  it('rejects invalid density and oversized portions', () => {
    expect(() => calculateLabelPortion('100g', nutrition(), '1 tablespoon', 0)).toThrow()
    expect(() => calculateLabelPortion('100g', nutrition(), '100 tablespoons', 3)).toThrow()
  })
})
