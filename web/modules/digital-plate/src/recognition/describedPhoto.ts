import { z } from 'zod'
import { DISHES, PRODUCTS } from '@/data/foods'
import { DISH_NAME_EN_OVERRIDES, PRODUCT_NAMES_EN } from '@/data/names-en'
import type { Locale, Nutrition } from '@/types/nutrition'
import { createHostRecognizer, type TarelkaHost } from './hostBridge'
import type { WireResult } from './schema'
import { RecognizerResponseError, type FoodRecognizer } from './types'

/** The host describes visible food. The app owns reference portions and nutrition. */
export type DescribePhoto = (
  input: { image: string; locale: Locale },
  options: { signal: AbortSignal },
) => Promise<unknown>

const descriptionSchema = z.strictObject({
  kind: z.enum(['food', 'not_food', 'unclear']),
  dish: z.string().max(96).trim(),
  visibleFoods: z.array(z.string().max(96).trim().min(1)).max(5),
})

type ReferenceFood = { id: string; name: string; portion: number; nutrition: Nutrition }
type Labels = ReadonlyMap<string, ReferenceFood | null>
type AliasTable = Readonly<Record<string, readonly string[]>>
type DescriptionWire = WireResult | { kind: 'not_food' | 'unrecognized' }

const normalizeLabel = (label: string) => label.normalize('NFKD').toLowerCase().replace(/\p{M}/gu, '')
  .replace(/[^\p{L}\p{N}]+/gu, ' ').trim().replace(/^(?:a|an|the) +/, '')

function labelIndex(entries: readonly ReferenceFood[], english: Record<string, string>, aliases: AliasTable): Labels {
  const labels = new Map<string, ReferenceFood | null>()
  for (const entry of entries) {
    for (const name of [entry.id, entry.name, english[entry.id], ...(aliases[entry.id] ?? [])]) {
      if (!name) continue
      const key = normalizeLabel(name)
      const prior = labels.get(key)
      labels.set(key, prior === undefined || prior === entry ? entry : null)
    }
  }
  return labels
}

function lookup(labels: Labels, name: string): ReferenceFood | undefined {
  const label = normalizeLabel(name)
  if (labels.has(label)) return labels.get(label) ?? undefined
  const singulars: string[] = []
  if (label.endsWith('s')) singulars.push(label.slice(0, -1))
  if (label.endsWith('es')) singulars.push(label.slice(0, -2))
  if (label.endsWith('ies')) singulars.push(label.slice(0, -3) + 'y')
  const candidates = new Set(singulars.map((key) => labels.get(key)).filter(Boolean))
  return candidates.size === 1 ? candidates.values().next().value ?? undefined : undefined
}

const dishes = labelIndex(Object.values(DISHES).filter(({ id }) => id !== 'manual_meal'), DISH_NAME_EN_OVERRIDES, {
  borscht: ['borsch', 'borshch'],
  caesar_salad: ['chicken caesar salad', 'caesar salad with chicken'],
  omelette: ['omelet'],
})
const products = labelIndex(PRODUCTS, PRODUCT_NAMES_EN, {
  apple: ['green apple', 'red apple'],
  bread: ['croutons'],
  fries: ['fries'],
  mayo: ['mayonnaise'],
})

function referenceItem(food: ReferenceFood, english: Record<string, string>, _locale: Locale) {
  const name = english[food.id] ?? food.id.replaceAll('_', ' ')
  return { name, grams: food.portion, per100: food.nutrition }
}

/** Match only catalogue entries. A known whole dish and its ingredients must not both be counted. */
export function describePhotoToWire(raw: unknown, locale: Locale, model?: string): DescriptionWire {
  const parsed = descriptionSchema.safeParse(raw)
  if (!parsed.success) throw new RecognizerResponseError('invalid_response')
  const output = parsed.data
  if (output.kind !== 'food') {
    if (output.dish || output.visibleFoods.length) throw new RecognizerResponseError('invalid_response')
    return { kind: output.kind === 'not_food' ? 'not_food' : 'unrecognized' }
  }

  const singleProduct = lookup(products, output.dish)
  const dish = singleProduct ? undefined : lookup(dishes, output.dish)
  const entries = new Map<ReferenceFood, boolean>()
  const unmatchedFoods = new Map<string, string>()
  if (!output.visibleFoods.length && singleProduct) entries.set(singleProduct, true)
  for (const label of output.visibleFoods) {
    const product = lookup(products, label)
    const entry = product ?? lookup(dishes, label)
    if (entry) entries.set(entry, Boolean(product))
    else {
      const key = normalizeLabel(label)
      if (!unmatchedFoods.has(key)) unmatchedFoods.set(key, label)
    }
  }
  if (!dish && !entries.size) return { kind: 'unrecognized' }

  const items = dish ? [referenceItem(dish, DISH_NAME_EN_OVERRIDES, locale)] :
    [...entries].map(([entry, product]) => ({
      ...referenceItem(entry, product ? PRODUCT_NAMES_EN : DISH_NAME_EN_OVERRIDES, locale),
      ...(product && { code: entry.id }),
    }))
  const displayName = dish ? items[0].name : output.dish || items.map(({ name }) => name).join(' + ')
  return {
    dish: { name: displayName.slice(0, 120), code: dish?.id },
    items,
    unmatchedFoods: unmatchedFoods.size ? [...unmatchedFoods.values()] : undefined,
    confidence: 0.5,
    usesReferencePortions: true,
    model,
  }
}

export function createDescribedPhotoRecognizer(
  describePhoto: DescribePhoto,
  { providerName = 'photo-description', isAvailable }: Pick<TarelkaHost, 'providerName' | 'isAvailable'> = {},
): FoodRecognizer {
  return createHostRecognizer({
    providerName,
    isAvailable,
    async recognize({ image, locale }, { signal }) {
      return describePhotoToWire(await describePhoto({ image, locale }, { signal }), locale)
    },
  })
}
