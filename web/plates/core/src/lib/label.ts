import { NUTRIENT_KEYS, emptyNutrition } from '@/lib/nutrition'
import type { Nutrition } from '@/types/nutrition'

export type LabelBasis = '100g' | '100ml'
export type PortionUnit = 'g' | 'ml' | 'tbsp' | 'tsp'
export type ParsedLabel = {
  nutrition: Nutrition
  found: Partial<Nutrition>
  basis: LabelBasis | null
  convertedFromKj: boolean
  uncertainEnergy: boolean
  ambiguous: boolean
  missing: Array<'calories' | 'protein' | 'fat' | 'carbs'>
}

const NUMBER = String.raw`(\d+(?:\.\d+)?)`
const round = (value: number, digits = 3) => Math.abs(value) < 10 ** -digits
  ? Number(value.toPrecision(12))
  : Number(value.toFixed(digits))

const normalize = (text: string) => text
  .replace(/\u00a0/g, ' ')
  .replace(/(\d),(\d)/g, '$1.$2')
  .toLowerCase()

const readValue = (suffix: string, value: number, grams: boolean) => {
  if (!Number.isFinite(value)) return undefined
  // OCR may put the unit below its number. A new named field on that line,
  // such as "kcal: 120", starts its own measurement.
  const tail = suffix.trimStart()
  const wrapped = /^[^\S\r\n]*[\r\n]/.test(suffix)
  if (wrapped && /^(?:kcal|kj)[ \t]*[:=]?[ \t]*\d/i.test(tail)) return value
  const mass = /^(mg|milligrams?|g|grams?)(?!\p{L})/iu.exec(tail)
  const rest = mass ? tail.slice(mass[0].length) : tail
  if (/^[ \t]*(?:[-−–—~±/]|\.{2}|…|to\b|%)/i.test(rest)) return undefined
  if (!grams) return mass || /^(?:kj)(?=$|[^a-z])/i.test(tail) ? undefined : value
  if (mass) {
    if (wrapped && /^[ \t]*[:=]?[ \t]*\d/.test(rest)) return undefined
    return /^(?:mg|milligram)/i.test(mass[1]) ? value / 1000 : value
  }
  if (/^(?:microgram|mcg|[µμ]g|ug|kg|ml|kcal|kj|oz|lb|[,.]\d)/i.test(tail)) return undefined
  if (wrapped && /^\p{L}+\.?(?=[ \t]*(?:$|[\r\n]))/u.test(tail) && !FIELD_HEADING.test(tail)) return undefined
  return value
}

const valuesAfter = (text: string, alias: string, grams = false) => {
  const values = new Set<number>()
  const pattern = new RegExp(String.raw`(?:^|[^a-z])(?:${alias})[\s:–—=]{0,30}${NUMBER}`, 'gi')
  for (const match of text.matchAll(pattern)) {
    const tail = text.slice(match.index + match[0].length)
    const value = readValue(tail, Number(match[1]), grams)
    if (value !== undefined) values.add(value)
  }
  return values
}

// A flattened OCR table has no reliable association between headings and columns.
const hasServingColumn = (text: string) => {
  if (/(?:^|[^a-z])(?:per\s+(?:serving|portion|pack|unit))(?=$|[^a-z])/.test(text)) return true
  const headers = text.matchAll(/(?:^|[^a-z])per[ \t]+(\d+(?:\.\d+)?)[ \t]*(?:g|grams?|ml|millilit(?:re|er)s?)(?=$|[^a-z])/g)
  for (const match of headers) if (Number(match[1]) !== 100) return true
  if (/\d[ \t]*[|│\t][ \t]*\d+(?:\.\d+)?[ \t]*(?=$|[|│\t])/m.test(text)) return true
  return /\d[ \t]*(mg|g|kcal)[ \t]*(?:[|│\t]| {2,})[ \t]*\d+(?:\.\d+)?[ \t]*\1(?=$|[^a-z])/.test(text)
}

const FIELD_ALIASES: Record<Exclude<keyof Nutrition, 'calories'>, string> = {
  protein: String.raw`protein`,
  fat: String.raw`fat`,
  carbs: String.raw`carbohydrates?|carbs`,
  fiber: String.raw`fib(?:er|re)`,
  sugar: String.raw`sugars?`,
  saturatedFat: String.raw`saturated\s+fat`,
  salt: String.raw`salt`,
}

const FIELD_HEADING = new RegExp(`^(?:${Object.values(FIELD_ALIASES).join('|')}|calories)(?=$|[^a-z])`, 'i')

// Check the qualifier as well as the number. Otherwise "200–240 kcal"
// matches "240 kcal", even when the heading parser rejected the range.
const ENERGY_NAME = String.raw`(?:calories|kcal|kj)`
const LIMIT = String.raw`(?:[<>≤≥±~≈+−–—-]|\.{2}|…|(?:^|[^\p{L}])(?:under|over|about|from|to|up\s+to|at\s+(?:most|least)|(?:less|more)\s+than))`
const limitBefore = new RegExp(String.raw`${LIMIT}\s*$`, 'u')
const namedLimit = new RegExp(String.raw`(?:^|[^\p{L}])${ENERGY_NAME}[\s:=]*${LIMIT}\s*\d`, 'u')
const namedValue = new RegExp(String.raw`(?:^|[^\p{L}])${ENERGY_NAME}[\s:=]*${NUMBER}`, 'gu')
const withUnit = new RegExp(String.raw`${NUMBER}[ \t]*(kcal|kj)(?!\p{L})`, 'gu')

const isKj = (unit: string) => unit === 'kj'
const rangeFollows = (tail: string, unit?: string) => {
  // "240 kcal / 100 g" is a basis, not a second energy value.
  if (/^\s*\/\s*100\s*(?:g|ml)(?!\p{L})/u.test(tail)) return false
  // A slash also separates the two equivalent units on the same label.
  const pair = /^\s*\/\s*\d+(?:\.\d+)?\s*(kcal|kj)(?!\p{L})/u.exec(tail)
  if (unit && pair && isKj(unit) !== isKj(pair[1])) return false
  return /^\s*(?:[-−–—~±/]|\.{2,}|…|to)\s*\d/.test(tail)
}

const readEnergy = (text: string) => {
  const kcal = valuesAfter(text, 'calories|kcal')
  const kj = new Set<number>()
  let uncertainEnergy = namedLimit.test(text)
  for (const match of text.matchAll(namedValue)) {
    if (rangeFollows(text.slice(match.index + match[0].length))) uncertainEnergy = true
  }
  for (const match of text.matchAll(withUnit)) {
    const before = text.slice(0, match.index)
    const after = text.slice(match.index + match[0].length)
    if (limitBefore.test(before) || /\d[ \t]*\/\s*$|[.,]$/.test(before) || rangeFollows(after, match[2])) {
      uncertainEnergy = true
      continue
    }
    const values = isKj(match[2]) ? kj : kcal
    const value = Number(match[1])
    if (Number.isFinite(value)) values.add(value)
  }
  return { kcal, kj, uncertainEnergy }
}

export const parseLabel = (input: string): ParsedLabel => {
  const text = normalize(input)
  const nutrition = emptyNutrition()
  const found: Partial<Nutrition> = {}

  const { kcal, kj, uncertainEnergy } = readEnergy(text)
  let ambiguous = kcal.size > 1 || kj.size > 1
  const convertedFromKj = !uncertainEnergy && !kcal.size && kj.size === 1
  if (!uncertainEnergy && (kcal.size || convertedFromKj)) {
    nutrition.calories = convertedFromKj ? round([...kj][0] / 4.184) : [...kcal][0]
    found.calories = nutrition.calories
  }

  for (const key of Object.keys(FIELD_ALIASES) as Array<keyof typeof FIELD_ALIASES>) {
    const source = key === 'fat' ? text.replace(new RegExp(FIELD_ALIASES.saturatedFat, 'gi'), '#') : text
    const values = valuesAfter(source, FIELD_ALIASES[key], true)
    if (values.size > 1) ambiguous = true
    if (values.size === 1) {
      const [value] = values
      nutrition[key] = value
      found[key] = value
    }
  }

  // A mass inside a nutrient row is not a declaration of the label basis.
  const ml = /(?:^[ \t]*|(?:^|[^a-z])per[ \t]+)100[ \t]*(?:ml|millilit(?:re|er)s?)(?=$|[^a-z])/im.test(text)
  const g = /(?:^[ \t]*|(?:^|[^a-z])per[ \t]+)100[ \t]*(?:g|grams?)(?=$|[^a-z])/im.test(text)
  if (ambiguous || (ml && g) || ((ml || g) && hasServingColumn(text))) {
    return {
      nutrition: emptyNutrition(), found: {}, basis: null, convertedFromKj: false, uncertainEnergy, ambiguous: true,
      missing: ['calories', 'protein', 'fat', 'carbs'],
    }
  }
  const basis: LabelBasis | null = ml ? '100ml' : g ? '100g' : null
  const missing = (['calories', 'protein', 'fat', 'carbs'] as const).filter((key) => found[key] === undefined)
  return { nutrition, found, basis, convertedFromKj, uncertainEnergy, missing, ambiguous: false }
}

const SMALL = [
  'zero', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine',
  'ten', 'eleven', 'twelve', 'thirteen', 'fourteen', 'fifteen', 'sixteen', 'seventeen', 'eighteen', 'nineteen',
]
const TENS = ['twenty', 'thirty', 'forty', 'fifty', 'sixty', 'seventy', 'eighty', 'ninety']

const spokenInteger = (text: string) => {
  const words = text.split(/[ -]/)
  let value = 0
  if (words[1] === 'hundred') {
    const hundreds = words[0] === 'a' ? 1 : SMALL.indexOf(words[0])
    if (hundreds < 1 || hundreds > 9) return Number.NaN
    value = hundreds * 100
    words.splice(0, 2)
    if (words[0] === 'and' && words.length > 1) words.shift()
  }
  if (!words.length) return value
  const tens = TENS.indexOf(words[0])
  if (tens >= 0) {
    value += (tens + 2) * 10
    words.shift()
  }
  if (!words.length) return value
  if (words.length !== 1) return Number.NaN
  const last = words[0]
  const part = last === 'a' && !value ? 1 : SMALL.indexOf(last)
  if (part < 0 || (value > 0 && part === 0) || (tens >= 0 && part >= 10)) return Number.NaN
  return value + part
}

const parseQuantity = (text: string) => {
  if (/^(?:a )?half(?: a)?$/.test(text)) return 0.5
  const fraction = /^(?:(\d+) )?(\d+)\s*\/\s*(\d+)$/.exec(text)
  if (fraction) {
    const [, whole = '0', numerator, denominator] = fraction
    return Number(denominator) > 0 ? Number(whole) + Number(numerator) / Number(denominator) : Number.NaN
  }
  if (/^(?:\d+(?:[.,]\d+)?|[.,]\d+)$/.test(text)) return Number(text.replace(',', '.'))
  const extra = text.endsWith(' and a half')
  const base = extra ? text.slice(0, -' and a half'.length) : text
  const integer = /^\d+$/.test(base) ? Number(base) : spokenInteger(base)
  return integer + (extra ? 0.5 : 0)
}

// Match the complete quantity and one unit. Never borrow a number from a
// different part of a phrase, or infer a single gram from an unknown amount.
const UNITS: [PortionUnit, RegExp][] = [
  ['ml', /(?:ml|millilit(?:er|re)s?)$/],
  ['g', /(?:g|grams?)$/],
  ['tbsp', /(?:tablespoons?|tbsp)$/],
  ['tsp', /(?:teaspoons?|tsp)$/],
]

export const parsePortion = (input: string): { quantity: number; unit: PortionUnit } => {
  const text = normalize(input).trim().replace(/\s+/g, ' ').replace(/[.!?]$/, '').trim()
    .replace(/^(?:portion|weight|volume)[: ]+/, '')
  if (!text) throw new Error('Enter a portion such as 1 tablespoon or 20 g.')
  for (const [unit, pattern] of UNITS) {
    const match = pattern.exec(text)
    if (!match) continue
    const amount = text.slice(0, match.index).trim()
    const oneSpoon = /^(?:tablespoon|teaspoon)$/.test(text)
    if (!oneSpoon && !amount) break
    const quantity = oneSpoon ? 1 : parseQuantity(amount)
    if (!Number.isFinite(quantity)) break
    if (quantity <= 0) throw new Error('Portion size must be greater than zero.')
    if (unit === 'ml' && quantity > 3000) throw new Error('Volume cannot exceed 3000 ml.')
    if (unit === 'g' && quantity > 3000) throw new Error('Weight cannot exceed 3000 g.')
    if ((unit === 'tbsp' || unit === 'tsp') && quantity > 100) throw new Error('Enter at most 100 spoonfuls.')
    return { quantity, unit }
  }
  throw new Error('Enter a single quantity and unit, such as 25 g, 150 ml or two teaspoons.')
}

export type LabelCalculation = {
  nutrition: Nutrition
  snapshotNutrition: Nutrition
  grams: number
  volumeMl: number
  density: number
  formula: string
}

export const calculateLabelPortion = (
  basis: LabelBasis,
  nutrition: Nutrition,
  portionInput: string,
  densityInput: number,
): LabelCalculation => {
  if (basis !== '100g' && basis !== '100ml') throw new Error('Choose the label basis.')
  const density = densityInput
  if (!Number.isFinite(density) || density <= 0 || density > 5) {
    throw new Error('Density must be greater than 0 and at most 5 g/ml.')
  }
  const { quantity, unit } = parsePortion(portionInput)
  const spoonMl = unit === 'tbsp' ? 15 : unit === 'tsp' ? 5 : 0
  const volumeMl = spoonMl ? quantity * spoonMl : unit === 'ml' ? quantity : unit === 'g' ? quantity / density : 0
  const grams = unit === 'g' ? quantity : volumeMl * density
  if (!Number.isFinite(grams) || !Number.isFinite(volumeMl) || grams > 3000 || volumeMl > 3000) {
    throw new Error('Portion too large. Limit weight to 3000 g and volume to 3000 ml.')
  }
  const factor = basis === '100g' ? grams / 100 : volumeMl / 100
  const total = Object.fromEntries(NUTRIENT_KEYS.map((key) => [key, round(nutrition[key] * factor)])) as unknown as Nutrition
  const snapshotNutrition = basis === '100g'
    ? { ...nutrition }
    : Object.fromEntries(NUTRIENT_KEYS.map((key) => [key, round(nutrition[key] / density, 6)])) as unknown as Nutrition
  const roundedGrams = round(grams)
  const roundedVolume = round(volumeMl)
  const densityText = `${round(density)} g/ml`
  let formula = ''
  if (spoonMl) {
    formula = `${round(quantity)} × ${spoonMl} ml = ${roundedVolume} ml · ${roundedVolume} ml × ${densityText} = ${roundedGrams} g`
  } else if (unit === 'g') {
    formula = basis === '100ml'
      ? `${roundedGrams} g ÷ ${densityText} = ${roundedVolume} ml`
      : `Portion weight ${roundedGrams} g`
  } else {
    formula = `${roundedVolume} ml × ${densityText} = ${roundedGrams} g`
  }
  formula += basis === '100g'
    ? ` · scaled by ${roundedGrams} g / 100 g`
    : ` · scaled by ${roundedVolume} ml / 100 ml`
  return { nutrition: total, snapshotNutrition, grams, volumeMl, density, formula }
}
