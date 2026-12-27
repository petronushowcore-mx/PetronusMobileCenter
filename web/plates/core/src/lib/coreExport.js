const NUTRIENTS = [
  ['calories', 'kcal', 'Calories'],
  ['protein', 'g', 'Protein'],
  ['fat', 'g', 'Fat'],
  ['carbs', 'g', 'Carbohydrates'],
  ['fiber', 'g', 'Fibre'],
  ['sugar', 'g', 'Sugar'],
  ['saturatedFat', 'g', 'Saturated fat'],
  ['salt', 'g', 'Salt'],
]

// Preserve a known trace below the normal 0.001 resolution.
const round = (value) => Math.abs(value) < 0.001
  ? Number(value.toPrecision(12))
  : Number(value.toFixed(3))

const inRange = (value, min, max) => Number.isFinite(value) && value >= min && value <= max

export const isCalendarDay = (date) => {
  if (typeof date !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(date) || date.startsWith('0000-')) return false
  const parsed = new Date(date + 'T00:00:00Z')
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === date
}

const validateDiary = (meals, goals) => {
  const percentages = [goals?.proteinPercent, goals?.fatPercent, goals?.carbsPercent]
  if (!inRange(goals?.calories, 800, 10000) || percentages.some((value) => !inRange(value, 0, 100))
    || Math.abs(percentages.reduce((sum, value) => sum + value, 0) - 100) > 1e-8) {
    throw new Error('Check calories and the sum of macronutrient percentages in your diary targets.')
  }
  if (!Array.isArray(meals) || meals.length > 10000) throw new Error('Check the list of meals.')
  const ids = new Set()
  for (const [index, meal] of meals.entries()) {
    if (!isCalendarDay(meal?.date) || !Array.isArray(meal.items) || meal.items.length > 500) {
      throw new Error('Check the date and ingredients for meal number ' + (index + 1))
    }
    if (meal.id != null) {
      if (typeof meal.id !== 'string' || !meal.id || ids.has(meal.id)) throw new Error('Invalid or duplicate meal ID.')
      ids.add(meal.id)
    }
    if (meal.dayOffsetMinutes !== undefined
      && (!Number.isInteger(meal.dayOffsetMinutes) || meal.dayOffsetMinutes < -720 || meal.dayOffsetMinutes > 840)) {
      throw new Error('Invalid local day offset.')
    }
    for (const item of meal.items) {
      const missing = item?.missingNutrients
      if (missing !== undefined && (item.source !== 'custom' || !Array.isArray(missing)
        || missing.length !== new Set(missing).size || missing.length > NUTRIENTS.length - 1
        || missing.some((key) => key === 'calories' || !NUTRIENTS.some(([name]) => name === key)
          || item.nutrition?.[key] !== 0))) {
        throw new Error('Check the list of missing nutrients.')
      }
      if (!inRange(item?.grams, 1, 3000)
        || NUTRIENTS.some(([key]) => !inRange(item.nutrition?.[key], 0, key === 'calories' ? 2000 : 1000))) {
        throw new Error('Check the weight and nutritional values for meal number ' + (index + 1))
      }
    }
  }
}

// A blank input is unknown. A stored custom zero without an explicit mask
// predates this distinction and cannot be promoted to a confirmed zero.
export const nutrientCoverage = (items, emptyMeals = 0) => Object.fromEntries(
  NUTRIENTS.map(([key]) => {
    let missing = 0
    let unverified = 0
    for (const item of items) {
      if (item.missingNutrients?.includes(key)) missing++
      else if (item.missingNutrients === undefined && key !== 'calories'
        && item.source !== 'recipe' && item.source !== 'manual' && item.nutrition[key] === 0) unverified++
    }
    const known = items.length - missing - unverified
    return [key, {
      known_items: known, missing_items: missing, unverified_items: unverified, empty_meals: emptyMeals,
      complete: known > 0 && known === items.length && emptyMeals === 0,
    }]
  }),
)

const emptyNutrition = () => Object.fromEntries(NUTRIENTS.map(([key]) => [key, 0]))

const sumNutrition = (items) => items.reduce((total, item) => {
  for (const [key] of NUTRIENTS) total[key] += item.nutrition[key] * item.grams / 100
  return total
}, emptyNutrition())

const roundedNutrition = (nutrition) => Object.fromEntries(
  NUTRIENTS.map(([key]) => [key, round(nutrition[key])]),
)

const dayTimestamp = (date, offset) => {
  const twoDigits = (value) => String(value).padStart(2, '0')
  const minutes = Math.abs(offset ?? 0)
  const sign = offset < 0 ? '-' : '+'
  return date + 'T00:00:00' + sign + twoDigits(Math.floor(minutes / 60)) + ':' + twoDigits(minutes % 60)
}

const baseRecord = (kind, externalId, type, title, occurredAt) => ({
  schema_version: '1.0',
  kind,
  source: 'tarelka',
  external_id: externalId,
  domain: 'nutrition',
  type,
  title,
  occurred_at: occurredAt,
})

export const createCoreRecords = (meals, goals, { synthetic = false } = {}) => {
  validateDiary(meals, goals)
  const byDay = new Map()
  for (const meal of meals) {
    if (!byDay.has(meal.date)) byDay.set(meal.date, [])
    byDay.get(meal.date).push(meal)
  }
  const records = []

  for (const date of [...byDay.keys()].sort()) {
    const dayMeals = byDay.get(date)
    const items = dayMeals.flatMap((meal) => meal.items)
    const totals = roundedNutrition(sumNutrition(items))
    const coverage = nutrientCoverage(items, dayMeals.filter((meal) => !meal.items.length).length)
    const nutrition = Object.fromEntries(NUTRIENTS.map(([key]) => [key, coverage[key].complete ? totals[key] : null]))
    const targets = {
      calories: round(goals.calories),
      protein: round(goals.calories * goals.proteinPercent / 100 / 4),
      fat: round(goals.calories * goals.fatPercent / 100 / 9),
      carbs: round(goals.calories * goals.carbsPercent / 100 / 4),
    }
    const deviations = Object.fromEntries(
      Object.keys(targets).map((key) => [key, coverage[key].complete ? round(nutrition[key] - targets[key]) : null]),
    )
    // Keep the source calendar date even when the export runs in another time zone.
    const offsets = new Set(dayMeals.map((meal) => meal.dayOffsetMinutes))
    const offset = offsets.size === 1 ? dayMeals[0].dayOffsetMinutes : undefined
    const occurredAt = dayTimestamp(date, offset)
    const provenance = { date, time_precision: 'day', day_offset_known: offset !== undefined }
    if (synthetic) provenance.synthetic = true

    records.push({
      ...baseRecord('observation', date, 'nutrition_day', `Nutrition for ${date}`, occurredAt),
      summary: coverage.calories.complete
        ? `Meals logged — ${dayMeals.length}. ${nutrition.calories} kcal against a target of ${targets.calories} kcal.`
        : 'A diary entry has no ingredients. The daily total is unknown.',
      payload: { ...provenance, meal_count: dayMeals.length, coverage, nutrition, goals: targets, deviations },
    })

    // Keep source, kind and external_id so partial corrections replace full measurements.
    const unavailable = (key, scope) => ({
      ...baseRecord('metric', `${date}:${scope}:${key}`, 'nutrition_coverage',
        `Entries with data for ${key} on ${date}`, occurredAt),
      value: coverage[key].known_items, unit: 'items',
      payload: { ...provenance, nutrient: key, scope, coverage: coverage[key] },
    })
    for (const [key, unit, title] of NUTRIENTS) {
      if (!coverage[key].complete) {
        records.push(unavailable(key, 'total'))
        continue
      }
      records.push({
        ...baseRecord('metric', `${date}:total:${key}`, 'nutrition_total', `${title} on ${date}`, occurredAt),
        value: nutrition[key],
        unit,
        payload: { ...provenance, nutrient: key, scope: 'day', coverage: coverage[key] },
      })
    }

    for (const key of Object.keys(targets)) {
      const unit = key === 'calories' ? 'kcal' : 'g'
      records.push({
        ...baseRecord('metric', `${date}:goal:${key}`, 'nutrition_goal', `Target for ${key}, ${date}`, occurredAt),
        value: targets[key],
        unit,
        payload: { ...provenance, nutrient: key },
      })
      if (!coverage[key].complete) {
        records.push(unavailable(key, 'deviation'))
        continue
      }
      records.push({
        ...baseRecord('metric', `${date}:deviation:${key}`, 'nutrition_deviation', `Deviation for ${key}, ${date}`, occurredAt),
        value: deviations[key],
        unit,
        payload: { ...provenance, nutrient: key, coverage: coverage[key], direction: deviations[key] > 0 ? 'above' : deviations[key] < 0 ? 'below' : 'on_target' },
      })
    }
  }

  if (synthetic) for (const record of records) record.tags = ['synthetic']
  return records
}

export const createCoreJsonl = (meals, goals, options) => {
  const records = createCoreRecords(meals, goals, options)
  return records.length ? `${records.map((record) => JSON.stringify(record)).join('\n')}\n` : ''
}
