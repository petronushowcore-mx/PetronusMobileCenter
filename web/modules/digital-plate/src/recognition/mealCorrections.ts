import { DISHES, PRODUCTS } from '@/data/foods'
import { dishName, itemName, normalizeQuery, productName } from '@/data/localize'
import { DICTATION_CARDINALS, DICTATION_FOOD_ALIASES } from '@/i18n/dictationLexicon'
import { MAX_GRAMS } from '@/lib/nutrition'
import { unitGrams, withGrams } from '@/lib/units'
import type { Locale, MealItem } from '@/types/nutrition'

type VolumeUnit = 'tablespoon' | 'teaspoon' | 'cup' | 'milliliter' | 'liter'
type Measure = { amount: number; unit: VolumeUnit | 'gram' | 'kilogram' | 'piece' }
type Quantity = { name: string; measure: Measure }
type Removal = { item?: MealItem; pending?: string }

export type MealCorrectionChange = {
  kind: 'add' | 'remove' | 'set'
  name: string
  grams?: number
  previousGrams?: number
  conversion?: { amount: number; unit: VolumeUnit; milliliters: number }
}

export type MealCorrectionPreview = {
  items: MealItem[]
  changes: MealCorrectionChange[]
  unresolved: string[]
  removedPendingNames: string[]
}

// FDA household equivalents: 15 mL per tablespoon, 5 mL per teaspoon, 240 mL per cup.
// https://www.fda.gov/regulatory-information/search-fda-guidance-documents/guidance-industry-guidelines-determining-metric-equivalents-household-measures
// Spoon weights come from the same food table as the manual editor. Milk uses 244 g/cup (USDA).
// https://www.ars.usda.gov/ARSUserFiles/80400530/pdf/8586/csfii85_4days_codebook.pdf
const VOLUME_ML: Record<VolumeUnit, number> = { tablespoon: 15, teaspoon: 5, cup: 240, milliliter: 1, liter: 1000 }

const UNITS: ReadonlyArray<readonly [Measure['unit'], RegExp]> = [
  ['tablespoon', /^(?:tablespoons?|tbsp)(?= |$)/u],
  ['teaspoon', /^(?:teaspoons?|tsp)(?= |$)/u],
  ['cup', /^cups?(?= |$)/u],
  ['milliliter', /^(?:millilit(?:er|re)s?|ml)(?= |$)/u],
  ['liter', /^(?:lit(?:er|re)s?|l)(?= |$)/u],
  ['kilogram', /^(?:kilograms?|kilos?|kg)(?= |$)/u],
  ['gram', /^(?:grams?|g)(?= |$)/u],
  ['piece', /^(?:pieces?|pcs?)(?= |$)/u],
]

function readNumber(words: string[]) {
  const numeric = words[0]?.match(/^(\d+(?:[.,]\d+)?)(?:\/(\d+))?$/u)
  if (numeric) return { amount: Number(numeric[1].replace(',', '.')) / Number(numeric[2] ?? 1), consumed: 1 }

  let amount = 0
  let consumed = 0
  let largestNext = Infinity
  for (const word of words) {
    if (word === 'and' && largestNext === 100 && amount >= 100) {
      consumed++
      largestNext = 99
      continue
    }
    if ((word === 'hundred' || word === 'thousand') && consumed === 1 && amount >= 1 && amount < 10) {
      largestNext = word === 'hundred' ? 100 : 1000
      amount *= largestNext
      consumed++
      continue
    }
    const value = DICTATION_CARDINALS.get(word)
    if (value === undefined || value >= largestNext) break
    amount += value
    consumed++
    largestNext = value >= 1000 ? 1000 : value >= 100 ? 100 : value >= 20 ? 10 : 0
  }
  return { amount, consumed }
}

function cleanName(value: string) {
  return normalizeQuery(value).replace(/[^\p{L}\p{N}]+/gu, ' ').trim()
}

function nameStem(value: string) {
  return cleanName(value).split(' ').map((word) => word.replace(
    /^([a-z]{3,}[^s])s$/u,
    '$1',
  )).join(' ')
}

const CATALOGUE = [
  ...PRODUCTS.map((product) => ({
    productId: product.id, nutrition: product.nutrition, dishCode: undefined,
    names: [product.id, productName(product.id, 'en'), ...product.name.split(' / '), ...(DICTATION_FOOD_ALIASES.get(product.id) ?? [])],
  })),
  ...Object.values(DISHES).filter((dish) => dish.id !== 'manual_meal').map((dish) => ({
    dishCode: dish.id, nutrition: dish.nutrition, productId: undefined,
    names: [dish.id, dishName(dish.id, 'en'), dish.name],
  })),
]

function matching<T>(value: string, entries: readonly T[], names: (entry: T) => readonly string[]) {
  const key = cleanName(value)
  if (!key) return []
  const exact = entries.filter((entry) => names(entry).some((name) => cleanName(name) === key))
  if (exact.length) return exact
  const stem = nameStem(key)
  return entries.filter((entry) => names(entry).some((name) => nameStem(name) === stem))
}

function catalogueNames(item: Pick<MealItem, 'productId' | 'dishCode'>) {
  return CATALOGUE.find((food) => item.productId
    ? item.productId === food.productId
    : item.dishCode && item.dishCode === food.dishCode)?.names ?? []
}

function itemNames(item: MealItem) {
  return item.label ? [item.label, ...catalogueNames(item)] : catalogueNames(item)
}

function normalizeSpeech(input: string) {
  return normalizeQuery(input.replace(/[\r\n]+/g, ';'))
    .replace(/(?<=\d)\s*(g|kg|ml|tbsp|tsp)\.(?=\s+\p{L})/gu, ' $1 ')
    .replace(/(?<=\d)(?=[a-z])/gu, ' ')
    .replace(/(?<![\p{L}])half (?:a |an )?(?=(?:cups?|kilograms?|kilos?)\s)/gu, 'half ')
    .replace(/[–—:]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
}

const FILLER = /^(?:(?:instead of that|in the photo|on the plate|please|plus|and|there (?:is|are)) +)+/u
const ADD = /^add(?: another)? +/u
const SET = /^(?:set|change) +/u
const REMOVE = /^(?:remove|delete|no) +(.+)$/u
const REPLACE = /^replace +(.+?) +with +(.+)$/u

function removeName(clause: string) {
  return (clause.match(REMOVE) ?? clause.match(
    /^(.+?)\s*(?:,\s*|\s+)(?:isn't there|aren't there|is not there|are not there)$/u,
  ))?.[1].trim()
}

function measureFrom(words: string[]) {
  const { amount, consumed } = readNumber(words)
  const remainder = words.slice(consumed).join(' ')
  for (const [unit, pattern] of UNITS) {
    const measure = pattern.exec(remainder)
    if (measure && (consumed || ['cup', 'kilogram', 'liter', 'tablespoon', 'teaspoon'].includes(unit))) {
      return { measure: { amount: consumed ? amount : 1, unit }, rest: remainder.slice(measure[0].length).trim() }
    }
  }
}

function quantity(clause: string): Quantity | undefined {
  const words = clause.replace(FILLER, '').replace(/ - /g, ' ').replace(
    / +(?:in total|total)$/u, '',
  ).trim().split(' ')
  const leading = measureFrom(words)
  if (leading?.rest) return { name: leading.rest.replace(/^of +/u, ''), measure: leading.measure }
  for (let index = 1; index < words.length; index++) {
    const trailing = measureFrom(words.slice(index))
    if (trailing && !trailing.rest) return { name: words.slice(0, index).join(' '), measure: trailing.measure }
  }
}

function clausesFrom(transcript: string) {
  const clauses: string[] = []
  // Keep decimal separators within a clause.
  const segments = normalizeSpeech(transcript).split(
    /;|[!?]|(?<!\d)[.,]|[.,](?!\d)/u,
  )
  for (const segment of segments) {
    let start = 0
    for (const conjunction of segment.matchAll(/ +and +/gu)) {
      const before = segment.slice(start, conjunction.index).trim().replace(FILLER, '')
      const after = segment.slice(conjunction.index + conjunction[0].length).trim()
      if ((removeName(before) || REPLACE.test(before) || quantity(before.replace(ADD, '').replace(SET, '')))
        && (ADD.test(after) || SET.test(after) || REMOVE.test(after) || REPLACE.test(after) || measureFrom(after.split(' ')))) {
        clauses.push(segment.slice(start, conjunction.index).trim())
        start = conjunction.index + conjunction[0].length
      }
    }
    const tail = segment.slice(start).trim()
    if (tail) clauses.push(tail)
  }

  // Speech transcription can insert a sentence boundary between the ingredient and its negation.
  return clauses.flatMap((clause, index) => {
    const standaloneNegation = /^(?:isn't there|aren't there|is not there|are not there)$/u
    if (standaloneNegation.test(clause) && index > 0) {
      const previous = clauses[index - 1]
      if (!quantity(previous) && !removeName(previous) && !REPLACE.test(previous) && !ADD.test(previous) && !SET.test(previous)) return []
    }
    return standaloneNegation.test(clauses[index + 1] ?? '') && !quantity(clause) && !removeName(clause)
      && !REPLACE.test(clause) && !ADD.test(clause) && !SET.test(clause) && !standaloneNegation.test(clause)
      ? [clause + ' ' + clauses[index + 1]] : [clause]
  })
}

function toGrams(measure: Measure, item: MealItem): { grams: number; conversion?: MealCorrectionChange['conversion'] } | undefined {
  const { unit, amount } = measure
  if (unit === 'gram') return { grams: amount }
  if (unit === 'kilogram') return { grams: amount * 1000 }
  if (unit === 'piece') {
    const weight = unitGrams(item, 'piece')
    return weight ? { grams: amount * weight } : undefined
  }

  const milliliters = amount * VOLUME_ML[unit]
  const spoonWeight = unitGrams(item, 'spoon')
  // A spoon weight works for other liquid volumes only for products with a settled volume convention.
  const spoonAsVolume = unit === 'tablespoon' || unit === 'teaspoon' || item.productId === 'oil' || item.productId === 'soy'
  const gramsPerMl = item.productId === 'milk' ? 244 / 240 : spoonWeight && spoonAsVolume ? spoonWeight / 15 : undefined
  if (!gramsPerMl) return undefined
  return { grams: milliliters * gramsPerMl, conversion: { amount, unit, milliliters } }
}

export function parseMealCorrections(
  transcript: string,
  currentItems: readonly MealItem[],
  pendingNames: readonly string[] = [],
  locale: Locale = 'en',
): MealCorrectionPreview {
  let items = [...currentItems]
  const changes: MealCorrectionChange[] = []
  const unresolved: string[] = []
  const removedPendingNames: string[] = []
  const usedIds = new Set(items.map((item) => item.id))

  const findRemoval = (name: string): Removal | undefined => {
    const found = matching(name, items, itemNames)
    const pending = matching(name, pendingNames.filter((label) => !removedPendingNames.includes(label)), (label) => [label])
    if (found.length + pending.length !== 1) return undefined
    return found[0] ? { item: found[0] } : { pending: pending[0] }
  }

  const remove = ({ item, pending }: Removal) => {
    if (item) {
      items = items.filter((entry) => entry.id !== item.id)
      changes.push({ kind: 'remove', name: itemName(item, locale), previousGrams: item.grams })
    } else if (pending) {
      removedPendingNames.push(pending)
      changes.push({ kind: 'remove', name: pending })
    }
  }

  const update = ({ name, measure }: Quantity, mode: 'add' | 'upsert' | 'set', ignoreItem?: MealItem) => {
    const preceding = matching(name, items.filter((item) => item.id !== ignoreItem?.id), itemNames)
    if (preceding.length > 1 || (mode === 'set' && preceding.length !== 1)) return undefined
    const existing = preceding[0]
    const foods = existing ? [] : matching(name, CATALOGUE, (entry) => entry.names)
    if (!existing && foods.length !== 1) return undefined
    const matched = foods[0]
    const item: MealItem = existing ?? {
      id: '', productId: matched.productId, dishCode: matched.dishCode,
      grams: 0, nutrition: matched.nutrition, source: 'manual',
    }
    const conversion = toGrams(measure, item)
    if (!conversion || !Number.isFinite(conversion.grams) || conversion.grams < 0.5) return undefined
    const grams = Math.round(conversion.grams) + (existing && mode === 'add' ? existing.grams : 0)
    if (grams > MAX_GRAMS) return undefined
    return { item: withGrams(item, grams), existing, conversion: conversion.conversion }
  }

  const applyUpdate = ({ item, existing, conversion }: NonNullable<ReturnType<typeof update>>) => {
    if (existing) {
      items = items.map((entry) => entry.id === item.id ? item : entry)
    } else {
      let ordinal = 1
      const base = 'dictated-' + (item.productId ?? item.dishCode)
      while (usedIds.has(base + '-' + ordinal)) ordinal++
      item.id = base + '-' + ordinal
      usedIds.add(item.id)
      items.push(item)
    }
    changes.push({
      kind: existing ? 'set' : 'add', name: itemName(item, locale), grams: item.grams,
      ...(existing ? { previousGrams: existing.grams } : {}),
      ...(conversion ? { conversion } : {}),
    })
  }

  for (const raw of clausesFrom(transcript)) {
    const clause = raw.replace(FILLER, '')
    const replacement = clause.match(REPLACE)
    if (replacement) {
      const target = findRemoval(replacement[1])
      const measured = quantity(replacement[2].replace(ADD, ''))
      const next = target && measured ? update(measured, 'upsert', target.item) : undefined
      if (target && next) {
        remove(target)
        applyUpdate(next)
      } else unresolved.push(raw)
      continue
    }

    const removal = removeName(clause)
    if (removal) {
      const target = findRemoval(removal)
      if (target) remove(target)
      else unresolved.push(raw)
      continue
    }

    const explicitSet = SET.test(clause)
    const measured = quantity(clause.replace(ADD, '').replace(SET, ''))
    const next = measured ? update(measured, explicitSet ? 'set' : ADD.test(clause) ? 'add' : 'upsert') : undefined
    if (next) applyUpdate(next)
    else unresolved.push(raw)
  }

  return { items, changes, unresolved, removedPendingNames }
}
